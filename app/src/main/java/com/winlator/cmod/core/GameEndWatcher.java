package com.winlator.cmod.core;

import android.os.Handler;
import android.os.HandlerThread;
import android.os.Process;
import android.os.SystemClock;
import android.util.Log;

/**
 * Closes a game's session once the game is gone and Wine does not do it itself (see WineSession). It looks at the
 * processes only while the game starts and after a window closes, so it costs nothing during play.
 */
public final class GameEndWatcher {
    private static final String TAG = "GameEndWatcher";
    private static final long LOOK_EVERY_MS = 2000;
    /** A launcher may take a moment to hand over to its game. */
    static final long GONE_AFTER_MS = 6000;
    /** No program at all since Wine was ready: it could not start, or ended between two looks. */
    static final long NEVER_SEEN_AFTER_MS = 30000;
    private static final long GIVE_WINE_MS = 5000;

    private final HandlerThread thread = new HandlerThread("GameEndWatcher", Process.THREAD_PRIORITY_BACKGROUND);
    private Handler handler;
    private volatile boolean programSeen = false;
    private long emptySince = 0;
    private volatile boolean closing = false;
    private volatile boolean stopped = false;

    public synchronized void start() {
        if (handler != null || stopped) return;
        thread.start();
        handler = new Handler(thread.getLooper());
        handler.postDelayed(look, LOOK_EVERY_MS);
    }

    public synchronized void stop() {
        stopped = true;
        if (handler != null) {
            handler.removeCallbacksAndMessages(null);
            thread.quit();
        }
    }

    /** A window closed: the game may have ended. */
    public synchronized void onWindowClosed() {
        if (handler == null || stopped || closing) return;
        handler.removeCallbacks(look);
        handler.postDelayed(look, LOOK_EVERY_MS);
    }

    /** True once this watcher is closing the session, whose exit code then says nothing about the game. */
    public boolean isClosing() {
        return closing;
    }

    /** True when it is closing a session in which no program was ever seen. */
    public boolean neverSawProgram() {
        return closing && !programSeen;
    }

    private final Runnable look = this::look;

    private void look() {
        if (stopped || closing) return;
        WineSession.Snapshot now = WineSession.look();
        if (now.program) {
            programSeen = true;
            emptySince = 0;
            return; // until the next window closes
        }
        long time = SystemClock.uptimeMillis();
        if (!now.onlyWineLeft()) emptySince = 0;
        else if (emptySince == 0) emptySince = time;
        if (emptySince != 0 && isOver(programSeen, time - emptySince)) {
            closing = true;
            Log.i(TAG, "No program left in the session (" + (programSeen ? "it ended" : "none was seen") + "): closing Wine's desktop");
            Process.sendSignal(now.winhandlerPid, 15);
            handler.postDelayed(this::insist, GIVE_WINE_MS);
            return;
        }
        handler.postDelayed(look, LOOK_EVERY_MS);
    }

    static boolean isOver(boolean programSeen, long emptyForMs) {
        return emptyForMs >= (programSeen ? GONE_AFTER_MS : NEVER_SEEN_AFTER_MS);
    }

    private void insist() {
        if (stopped) return;
        WineSession.Snapshot now = WineSession.look();
        if (now.explorerPid == 0 || now.program) return;
        Log.w(TAG, "Wine's desktop is still open: ending it");
        Process.sendSignal(now.explorerPid, 15);
    }
}
