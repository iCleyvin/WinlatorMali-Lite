package com.winlator.cmod.container;

import android.app.Activity;
import android.content.Context;
import android.content.SharedPreferences;
import android.util.Log;
import android.widget.TextView;

import com.winlator.cmod.R;
import com.winlator.cmod.contentdialog.ContentDialog;
import com.winlator.cmod.contents.ContentDownloads;
import com.winlator.cmod.core.AppUtils;
import com.winlator.cmod.core.ErrorReport;
import com.winlator.cmod.core.FileUtils;
import com.winlator.cmod.core.StringUtils;
import com.winlator.cmod.xenvironment.ImageFs;

import java.io.File;
import java.util.ArrayList;
import java.util.List;

/**
 * Winlator Mali Lite: what an interrupted container creation or content download leaves behind, found once per start
 * of the app. Our own staging folders (".creating-xuser-N", "content_downloads/...") are removed and the player is told
 * what went and how much space came back. A container folder without its settings file (left by older versions) is
 * only offered for deletion. A folder holding a ".container" file is never deleted.
 */
public final class LeftoverCleanup {
    private static final String TAG = "LeftoverCleanup";
    private static final String PREFS = "leftover_cleanup";
    private static boolean ranThisProcess = false;

    private LeftoverCleanup() {}

    private static class Report {
        final List<String> removed = new ArrayList<>();
        long freed;
        final List<String> recovered = new ArrayList<>();
        final List<String> problems = new ArrayList<>();
        final List<File> unfinished = new ArrayList<>();
        long unfinishedSize;
    }

    public static synchronized void run(Activity activity) {
        if (ranThisProcess) return;
        ranThisProcess = true;
        Context app = activity.getApplicationContext();
        new Thread(() -> {
            Report report = sweep(app);
            activity.runOnUiThread(() -> show(activity, app, report));
        }, TAG).start();
    }

    private static Report sweep(Context context) {
        Report report = new Report();
        File home = new File(ImageFs.find(context).getRootDir(), "home");
        try {
            sweepStaging(home, report);
            sweepDownloads(new File(context.getFilesDir(), "content_downloads"), report);
            findUnfinished(context, home, report);
        } catch (Exception e) {
            report.problems.add("Checking for leftovers failed: " + ErrorReport.describe(e));
        }
        return report;
    }

    private static File[] list(File dir) {
        File[] files = dir.listFiles();
        return files != null ? files : new File[0];
    }

    // Container creations cut short. One with its settings file only missed the final move: that move is done now.
    private static void sweepStaging(File home, Report report) {
        for (File dir : list(home)) {
            String name = dir.getName();
            if (!name.startsWith(ContainerManager.STAGING_PREFIX) || ContainerManager.isStagingInUse(name) || FileUtils.isSymlink(dir)) continue;
            if (new File(dir, ".container").exists()) {
                File target = new File(home, name.substring(ContainerManager.STAGING_PREFIX.length()));
                if (!target.exists() && dir.renameTo(target))
                    report.recovered.add(target.getName());
                else
                    report.problems.add(dir + " holds a finished container that could not be moved to " + target + " (already there?). It was left as it is.");
                continue;
            }
            removeDir(dir, "an interrupted container creation (" + name + ")", report);
        }
    }

    // Downloads cut short: nothing in this process is downloading yet, so every folder there is a leftover.
    private static void sweepDownloads(File downloads, Report report) {
        if (!ContentDownloads.getActiveTasks().isEmpty()) return;
        for (File dir : list(downloads)) removeDir(dir, "an interrupted download (" + dir.getName() + ")", report);
    }

    private static void removeDir(File dir, String what, Report report) {
        long size = FileUtils.getDirectorySize(dir);
        if (FileUtils.delete(dir)) {
            report.removed.add(what);
            report.freed += size;
        } else {
            report.problems.add("Could not remove " + dir + ", left by " + what + ".");
        }
    }

    // Container folders without a settings file, as older versions left them when a creation was cut short. There is
    // no way to be sure nobody wants one, so they are offered, not removed.
    private static void findUnfinished(Context context, File home, Report report) {
        SharedPreferences prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
        for (File dir : list(home)) {
            if (!dir.getName().matches(ImageFs.USER + "-\\d+") || !dir.isDirectory() || FileUtils.isSymlink(dir)) continue;
            if (new File(dir, ".container").exists() || list(dir).length == 0) continue;
            if (prefs.getBoolean(keepKey(dir), false)) continue;
            report.unfinished.add(dir);
            report.unfinishedSize += FileUtils.getDirectorySize(dir);
        }
    }

    private static String keepKey(File dir) {
        return "kept:" + dir.getName() + "@" + dir.lastModified();
    }

    private static void show(Activity activity, Context app, Report report) {
        for (String line : report.removed) Log.i(TAG, "Removed " + line);
        if (!report.removed.isEmpty()) {
            String what = report.removed.size() == 1 ? report.removed.get(0) : report.removed.size() + " leftovers of interrupted work";
            AppUtils.showToast(app, "Cleaned up " + what + ": " + StringUtils.formatBytes(report.freed) + " freed");
        }
        if (!report.recovered.isEmpty())
            AppUtils.showToast(app, "Finished setting up container " + String.join(", ", report.recovered) + " (its creation had been interrupted)");
        if (activity.isFinishing() || activity.isDestroyed()) return;
        if (!report.problems.isEmpty())
            ErrorReport.show(activity, "Leftovers not cleaned up", String.join("\n\n", report.problems));
        if (!report.unfinished.isEmpty()) offerUnfinished(activity, app, report);
    }

    private static void offerUnfinished(Activity activity, Context app, Report report) {
        StringBuilder names = new StringBuilder();
        for (File dir : report.unfinished) names.append(names.length() > 0 ? ", " : "").append(dir.getName());
        ContentDialog dialog = new ContentDialog(activity);
        boolean one = report.unfinished.size() == 1;
        dialog.setTitle(one ? "Unfinished container" : "Unfinished containers");
        dialog.setMessage("Found " + names + " (" + StringUtils.formatBytes(report.unfinishedSize) + ") without a settings file: "
            + "left by a container creation or copy that was interrupted. " + (one ? "It is" : "They are") + " not in your list of containers.\n\n"
            + "Delete " + (one ? "it" : "them") + " to free that space?");
        ((TextView) dialog.findViewById(R.id.BTConfirm)).setText("Delete");
        ((TextView) dialog.findViewById(R.id.BTCancel)).setText("Keep");
        dialog.setOnConfirmCallback(() -> new Thread(() -> {
            Report result = new Report();
            for (File dir : report.unfinished) {
                // Checked again: never delete a folder that has become a real container meanwhile.
                if (new File(dir, ".container").exists()) continue;
                removeDir(dir, dir.getName(), result);
            }
            activity.runOnUiThread(() -> {
                if (!result.removed.isEmpty())
                    AppUtils.showToast(app, "Deleted " + String.join(", ", result.removed) + ": " + StringUtils.formatBytes(result.freed) + " freed");
                if (!result.problems.isEmpty() && !activity.isFinishing() && !activity.isDestroyed())
                    ErrorReport.show(activity, "Could not delete everything", String.join("\n\n", result.problems));
            });
        }, TAG).start());
        dialog.setOnCancelCallback(() -> {
            SharedPreferences.Editor editor = app.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit();
            for (File dir : report.unfinished) editor.putBoolean(keepKey(dir), true);
            editor.apply();
        });
        dialog.show();
    }
}
