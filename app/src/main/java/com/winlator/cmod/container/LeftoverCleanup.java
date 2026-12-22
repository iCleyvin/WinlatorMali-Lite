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
 * what went and how much space came back; a staging folder marked done (ContainerManager.DONE_SUFFIX) is a finished
 * container and is put in place instead. A container folder without its settings file (left by older versions) is only
 * offered for deletion, and a container folder holding a ".container" file is never deleted.
 */
public final class LeftoverCleanup {
    private static final String TAG = "LeftoverCleanup";
    private static final String PREFS = "leftover_cleanup";
    private static boolean ranThisProcess = false;
    private static final String TOLD_KEY = "problems_told";

    private LeftoverCleanup() {}

    private static class Report {
        final List<String> removed = new ArrayList<>();
        long freed;
        final List<String> recovered = new ArrayList<>();
        // Each problem under a key naming the leftover and the reason, so the same one is told only once.
        final java.util.LinkedHashMap<String, String> problems = new java.util.LinkedHashMap<>();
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
            String why = ErrorReport.describe(e);
            report.problems.put("check|" + why, "Checking for leftovers failed: " + why);
        }
        return report;
    }

    private static File[] list(File dir) {
        File[] files = dir.listFiles();
        return files != null ? files : new File[0];
    }

    // Container creations and copies cut short. One marked done only missed the final move: that move is done now.
    // Anything else is moved aside in one rename (unless a creation is using it right now) and only then deleted.
    private static void sweepStaging(File home, Report report) {
        for (File dir : list(home)) {
            String name = dir.getName();
            if (FileUtils.isSymlink(dir)) continue;
            if (name.startsWith(ContainerManager.TRASH_PREFIX)) {
                removeDir(dir, "an interrupted cleanup (" + name + ")", report);
                continue;
            }
            if (!name.startsWith(ContainerManager.STAGING_PREFIX) || ContainerManager.isStagingInUse(name)) continue;
            if (name.endsWith(ContainerManager.DONE_SUFFIX)) {
                ContainerManager.removeStaleDoneMarker(dir);
                continue;
            }
            if (ContainerManager.isStagingDone(dir)) {
                File target = new File(home, name.substring(ContainerManager.STAGING_PREFIX.length()));
                String problem = ContainerManager.recoverStaging(dir, target);
                if (problem == null) report.recovered.add(nameOf(target));
                else if (!ContainerManager.isStagingInUse(name))
                    report.problems.put("recover|" + dir + "|" + problem, dir + " holds a finished container that could not be put in place: " + problem + " It was left as it is.");
                continue;
            }
            File aside = ContainerManager.moveStagingAside(dir);
            if (aside != null) removeDir(aside, "an interrupted container creation or copy (" + name + ")", report);
            else if (dir.exists() && !ContainerManager.isStagingInUse(name))
                report.problems.put("move|" + dir, "Could not move " + dir + " aside to remove it (left by an interrupted container creation or copy).");
        }
    }

    // The container's own name, as the list shows it ("xuser-5" only when its settings cannot be read).
    private static String nameOf(File containerDir) {
        try {
            String name = new org.json.JSONObject(FileUtils.readString(new File(containerDir, ".container"))).optString("name", "");
            if (!name.isEmpty()) return "\"" + name + "\"";
        } catch (Exception e) {
            Log.w(TAG, "Could not read the name of " + containerDir, e);
        }
        return containerDir.getName();
    }

    // Downloads cut short. A folder a download is using right now (here or in the Wine downloader) is left alone; the
    // others are moved aside in one rename and then deleted.
    private static void sweepDownloads(File downloads, Report report) {
        for (File dir : list(downloads)) {
            if (dir.getName().startsWith(ContentDownloads.TRASH_PREFIX)) {
                removeDir(dir, "an interrupted cleanup (" + dir.getName() + ")", report);
                continue;
            }
            File aside = ContentDownloads.moveWorkDirAside(dir);
            if (aside != null) removeDir(aside, "an interrupted download (" + dir.getName() + ")", report);
        }
    }

    private static void removeDir(File dir, String what, Report report) {
        long size = FileUtils.getDirectorySize(dir);
        if (FileUtils.delete(dir)) {
            report.removed.add(what);
            report.freed += size;
        } else {
            // Keyed by the folder only: at the next start the same folder is "an interrupted cleanup", still the same one.
            report.problems.put("remove|" + dir, "Could not remove " + dir + ", left by " + what + ".");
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
        if (!report.recovered.isEmpty()) {
            AppUtils.showToast(app, "Finished setting up container " + String.join(", ", report.recovered) + " (its creation had been interrupted)");
            // The list may have been read before: shown again with it.
            if (activity instanceof androidx.fragment.app.FragmentActivity && !activity.isFinishing() && !activity.isDestroyed()) {
                androidx.fragment.app.Fragment shown = ((androidx.fragment.app.FragmentActivity) activity).getSupportFragmentManager().findFragmentById(R.id.FLFragmentContainer);
                if (shown instanceof com.winlator.cmod.ContainersFragment) ((com.winlator.cmod.ContainersFragment) shown).reloadContainers();
            }
        }
        if (activity.isFinishing() || activity.isDestroyed()) return;
        List<String> newProblems = notToldYet(app, report.problems);
        if (!newProblems.isEmpty())
            ErrorReport.show(activity, "Leftovers not cleaned up", String.join("\n\n", newProblems));
        if (!report.unfinished.isEmpty()) offerUnfinished(activity, app, report);
    }

    // A leftover that cannot be removed is told once for each reason, not at every start. The ones gone since are
    // forgotten, so if one comes back it is told again.
    private static List<String> notToldYet(Context app, java.util.Map<String, String> problems) {
        SharedPreferences prefs = app.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
        java.util.Set<String> told = prefs.getStringSet(TOLD_KEY, java.util.Collections.emptySet());
        List<String> fresh = new ArrayList<>();
        for (java.util.Map.Entry<String, String> problem : problems.entrySet())
            if (!told.contains(problem.getKey())) fresh.add(problem.getValue());
        prefs.edit().putStringSet(TOLD_KEY, new java.util.HashSet<>(problems.keySet())).apply();
        return fresh;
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
        // Any way of closing it other than Delete (Keep, Back, a tap outside) keeps them, and they are not offered again.
        boolean[] deleting = {false};
        dialog.setOnConfirmCallback(() -> {
            deleting[0] = true;
            new Thread(() -> {
                Report result = new Report();
                for (File dir : report.unfinished) {
                    // Checked again: never delete a folder that has become a real container meanwhile.
                    if (new File(dir, ".container").exists()) continue;
                    removeDir(dir, dir.getName(), result);
                }
                // What could not be deleted was just told: it is kept as it is now, not offered at every start.
                keep(app, report.unfinished);
                activity.runOnUiThread(() -> {
                    if (!result.removed.isEmpty())
                        AppUtils.showToast(app, "Deleted " + String.join(", ", result.removed) + ": " + StringUtils.formatBytes(result.freed) + " freed");
                    if (!result.problems.isEmpty() && !activity.isFinishing() && !activity.isDestroyed())
                        ErrorReport.show(activity, "Could not delete everything", String.join("\n\n", result.problems.values()));
                });
            }, TAG).start();
        });
        dialog.setOnDismissListener(d -> {
            if (!deleting[0]) keep(app, report.unfinished);
        });
        dialog.show();
    }

    private static void keep(Context app, List<File> dirs) {
        SharedPreferences.Editor editor = app.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit();
        for (File dir : dirs) if (dir.exists()) editor.putBoolean(keepKey(dir), true);
        editor.apply();
    }
}
