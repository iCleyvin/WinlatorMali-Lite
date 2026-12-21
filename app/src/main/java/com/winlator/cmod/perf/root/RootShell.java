package com.winlator.cmod.perf.root;

import android.util.Log;

import com.winlator.cmod.core.ErrorReport;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.TimeUnit;

/**
 * Runs shell scripts as root through su. Only phones that have su see the root options; everything here
 * blocks, so call it off the main thread. Every failure comes back with its reason (su's exit code and error
 * output), for the player to see.
 */
public final class RootShell {
    private static final String TAG = "RootShell";
    private static final String[] SU_DIRS = {"/system/bin", "/system/xbin", "/sbin", "/debug_ramdisk", "/su/bin", "/system_ext/bin", "/vendor/bin"};
    // Long enough for the root manager's "allow?" prompt to be answered.
    private static final int TIMEOUT_S = 20;
    private static Boolean hasSu;

    private RootShell() {}

    /** What a script run as root gave back. When ok is false, error says why, in words for the player. */
    public static final class Result {
        public final boolean ok;
        public final String out;
        public final String error;

        private Result(boolean ok, String out, String error) {
            this.ok = ok;
            this.out = out;
            this.error = error;
        }

        static Result failed(String error) {
            Log.w(TAG, error);
            return new Result(false, "", error);
        }
    }

    /** True when an su binary is installed. Whether the player grants it is only known when it runs. */
    public static synchronized boolean hasSu() {
        if (hasSu != null) return hasSu;
        boolean found = false;
        for (String dir : SU_DIRS) {
            if (new File(dir, "su").exists()) { found = true; break; }
        }
        String path = System.getenv("PATH");
        if (!found && path != null) {
            for (String dir : path.split(":")) {
                if (!dir.isEmpty() && new File(dir, "su").exists()) { found = true; break; }
            }
        }
        hasSu = found;
        return found;
    }

    /** Runs the script as root and waits for it (at most TIMEOUT_S seconds). */
    public static Result exec(String script) {
        if (!hasSu()) return Result.failed("This phone has no su (it is not rooted).");
        Process process = null;
        try {
            process = new ProcessBuilder("su").start();
            Drain out = new Drain(process.getInputStream());
            Drain err = new Drain(process.getErrorStream());
            out.start();
            err.start();
            try (OutputStream in = process.getOutputStream()) {
                in.write((script + "\nexit\n").getBytes(StandardCharsets.UTF_8));
            }
            if (!process.waitFor(TIMEOUT_S, TimeUnit.SECONDS)) {
                return Result.failed("su did not answer within " + TIMEOUT_S + " s. If your root manager asked for"
                    + " permission, allow Winlator Mali Lite there and try again.");
            }
            out.join(2000);
            err.join(2000);
            int code = process.exitValue();
            if (code != 0) {
                String why = err.text().trim();
                if (why.isEmpty()) why = out.text().trim();
                return Result.failed("su ended with code " + code + (why.isEmpty() ? "" : ": " + why)
                    + ". If root was refused, allow Winlator Mali Lite in your root manager.");
            }
            return new Result(true, out.text(), null);
        } catch (Exception e) {
            return Result.failed("Could not run su: " + ErrorReport.describe(e));
        } finally {
            if (process != null) process.destroy();
        }
    }

    /**
     * Starts a script as root that keeps running. Its stdin stays open: the script can wait on it with
     * "read -t" and ends when stop() closes it, or when the app dies and the pipe breaks. Returns null and
     * fills {@code error[0]} when it could not start.
     */
    public static Process start(String script, String[] error) {
        if (!hasSu()) {
            error[0] = "This phone has no su (it is not rooted).";
            return null;
        }
        try {
            return new ProcessBuilder("su", "-c", script)
                .redirectErrorStream(true)
                .redirectOutput(new File("/dev/null"))
                .start();
        } catch (Exception e) {
            error[0] = "Could not run su: " + ErrorReport.describe(e);
            Log.w(TAG, error[0]);
            return null;
        }
    }

    public static void stop(Process process) {
        if (process == null) return;
        try {
            process.getOutputStream().close();
            if (!process.waitFor(3, TimeUnit.SECONDS)) process.destroy();
        } catch (Exception e) {
            // The watcher is gone either way: destroy() ends it if closing its input did not.
            process.destroy();
        }
    }

    /** Reads a stream to the end on its own thread, so a full stderr pipe can never block su. */
    private static final class Drain extends Thread {
        private final InputStream stream;
        private final ByteArrayOutputStream buffer = new ByteArrayOutputStream();

        Drain(InputStream stream) {
            super("RootShellDrain");
            this.stream = stream;
            setDaemon(true);
        }

        @Override
        public void run() {
            byte[] chunk = new byte[4096];
            int n;
            try {
                while ((n = stream.read(chunk)) != -1) {
                    synchronized (buffer) { buffer.write(chunk, 0, n); }
                }
            } catch (Exception e) {
                // The stream closes when su is destroyed on a timeout; what was read so far is kept.
            }
        }

        String text() {
            synchronized (buffer) { return new String(buffer.toByteArray(), StandardCharsets.UTF_8); }
        }
    }
}
