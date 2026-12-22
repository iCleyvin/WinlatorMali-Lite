package com.winlator.cmod.core;

import android.app.Activity;
import android.app.Application;
import android.content.Context;
import android.content.SharedPreferences;
import android.os.Handler;
import android.os.Looper;
import android.text.TextUtils;
import android.util.Log;
import android.view.View;
import android.widget.TextView;

import com.winlator.cmod.R;
import com.winlator.cmod.contentdialog.ContentDialog;

/**
 * Winlator Mali Lite: every failure the player can run into ends in a message that says what failed, with the
 * error itself (file, command, exit code, output) and what to do. Nothing fails in silence.
 */
public final class ErrorReport {
    private static final String TAG = "ErrorReport";
    private static final String PREFS = "error_report";
    private static final String KEY_TITLE = "pending_title";
    private static final String KEY_DETAIL = "pending_detail";
    // At most this share of the screen's height for the text, so the button stays on screen (854x480 too).
    private static final float MAX_TEXT_SHARE = 0.4f;

    private ErrorReport() {}

    // ---- Failures found away from any screen (a settings file that could not be written...) ----

    private static volatile java.lang.ref.WeakReference<Activity> foreground = new java.lang.ref.WeakReference<>(null);
    private static boolean tracking = false;

    /** Follows which screen is in front, so report() can put its dialog there. Call from each activity's onCreate. */
    public static synchronized void track(Application application) {
        if (tracking || application == null) return;
        tracking = true;
        application.registerActivityLifecycleCallbacks(new Application.ActivityLifecycleCallbacks() {
            @Override public void onActivityResumed(Activity activity) { foreground = new java.lang.ref.WeakReference<>(activity); }
            @Override public void onActivityPaused(Activity activity) { if (foreground.get() == activity) foreground = new java.lang.ref.WeakReference<>(null); }
            @Override public void onActivityCreated(Activity activity, android.os.Bundle state) {}
            @Override public void onActivityStarted(Activity activity) {}
            @Override public void onActivityStopped(Activity activity) {}
            @Override public void onActivitySaveInstanceState(Activity activity, android.os.Bundle state) {}
            @Override public void onActivityDestroyed(Activity activity) {}
        });
    }

    /**
     * Any thread, any caller: a dialog on the screen in front; with no screen in front (the session is closing, the
     * app is in the background), a toast now and the same dialog at the next start of the app.
     */
    public static void report(Context context, String title, String detail) {
        Activity activity = foreground.get();
        if (activity != null && !activity.isFinishing() && !activity.isDestroyed()) {
            show(activity, title, detail);
            return;
        }
        Log.e(TAG, title + ": " + detail);
        if (context == null) return;
        saveForNextStart(context, title, detail);
        toast(context, title + ": " + detail);
    }

    /** A dialog that stays until the player closes it; its text can be selected and copied. Any thread. */
    public static void show(Activity activity, String title, String detail) {
        show(activity, title, detail, null);
    }

    /** As show(), running onClose (if any) when the player closes it. */
    public static void show(Activity activity, String title, String detail, Runnable onClose) {
        Log.e(TAG, title + ": " + detail);
        if (activity == null) return;
        activity.runOnUiThread(() -> {
            if (activity.isFinishing() || activity.isDestroyed()) {
                // The screen is going away: a dialog can't be attached to it, so a toast carries the message.
                AppUtils.showToast(activity.getApplicationContext(), title + ": " + detail);
                if (onClose != null) onClose.run();
                return;
            }
            ContentDialog dialog = new ContentDialog(activity);
            dialog.setTitle(title);
            dialog.setMessage(toHtml(detail));
            dialog.findViewById(R.id.BTCancel).setVisibility(View.GONE);
            dialog.setOnConfirmCallback(onClose);
            dialog.setCancelable(onClose == null);
            TextView message = dialog.findViewById(R.id.TVMessage);
            if (message != null) {
                message.setMaxHeight((int) (activity.getResources().getDisplayMetrics().heightPixels * MAX_TEXT_SHARE));
                message.setVerticalScrollBarEnabled(true);
                message.setTextIsSelectable(true);
            }
            dialog.show();
        });
    }

    /** A short message over whatever is on screen, for failures in the middle of a game. Any thread. */
    public static void toast(Context context, String text) {
        Log.e(TAG, text);
        if (context == null) return;
        Context app = context.getApplicationContext();
        new Handler(Looper.getMainLooper()).post(() -> AppUtils.showToast(app, text));
    }

    /**
     * Keeps a report for the next start of the app: a game session ends by restarting the app process, which
     * would take any dialog shown now with it. Written synchronously for that reason.
     */
    public static void saveForNextStart(Context context, String title, String detail) {
        Log.e(TAG, title + ": " + detail);
        if (context == null) return;
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
            .putString(KEY_TITLE, title)
            .putString(KEY_DETAIL, detail)
            .commit();
    }

    /** Shows (once) a report kept by saveForNextStart. */
    public static void showPending(Activity activity) {
        SharedPreferences prefs = activity.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
        String title = prefs.getString(KEY_TITLE, null);
        if (title == null) return;
        String detail = prefs.getString(KEY_DETAIL, "");
        prefs.edit().remove(KEY_TITLE).remove(KEY_DETAIL).apply();
        activity.getWindow().getDecorView().post(() -> show(activity, title, detail));
    }

    // ---- Problems found while a game session is being prepared ----

    private static final StringBuilder sessionProblems = new StringBuilder();

    /** Something the game will miss (a DXVK, a driver, Box64...), shown once the session has started. */
    public static void addSessionProblem(String problem) {
        Log.e(TAG, problem);
        synchronized (sessionProblems) {
            if (sessionProblems.length() > 0) sessionProblems.append("\n\n");
            sessionProblems.append(problem);
        }
    }

    /** The problems gathered so far, emptied; "" when there were none. */
    public static String takeSessionProblems() {
        synchronized (sessionProblems) {
            String text = sessionProblems.toString();
            sessionProblems.setLength(0);
            return text;
        }
    }

    /** "IOException: No space left on device", never just "null". */
    public static String describe(Throwable e) {
        if (e == null) return "unknown error";
        String message = e.getMessage();
        String name = e.getClass().getSimpleName();
        if (e.getCause() != null && e.getCause() != e && (message == null || message.isEmpty())) return describe(e.getCause());
        return message == null || message.isEmpty() ? name : name + ": " + message;
    }

    private static String toHtml(String text) {
        return TextUtils.htmlEncode(text == null ? "" : text).replace("\n", "<br>");
    }
}
