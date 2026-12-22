package com.winlator.cmod.contents;

import android.content.Context;
import android.content.Intent;
import android.net.Uri;
import android.os.Handler;
import android.os.Looper;

import androidx.core.content.ContextCompat;

import com.winlator.cmod.core.FileUtils;

import java.io.File;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Downloads and installs catalog contents independently of the screen that started them: several at a time, each in
 * its own staging directory, kept running in the background by ContentDownloadService. The Contents screen only shows
 * the state of each task.
 */
public final class ContentDownloads {
    public enum State {DOWNLOADING, INSTALLING, DONE, FAILED}

    public static class Task {
        public final String url;
        public final String name;
        public volatile State state = State.DOWNLOADING;
        public volatile long currentBytes;
        public volatile long totalBytes;
        public volatile int percent = -1;
        public volatile float speedMBs;
        public volatile String message;
        // Why it failed, exactly (network, HTTP status, storage, damaged archive...), for the error dialog.
        public volatile String detail;
        // The Contents screen has told the player how it ended.
        public volatile boolean resultShown;
        volatile boolean cancelled;

        Task(String url, String name) {
            this.url = url;
            this.name = name;
        }

        public boolean isActive() {
            return state == State.DOWNLOADING || state == State.INSTALLING;
        }

        public boolean wasCancelled() {
            return cancelled;
        }
    }

    public interface Listener {
        // Called on the main thread when a task finishes (DONE or FAILED); progress is read from the tasks.
        void onTaskFinished(Task task);
    }

    private static final int MAX_PARALLEL = 3;
    private static final Map<String, Task> tasks = new LinkedHashMap<>();
    private static final List<Listener> listeners = new CopyOnWriteArrayList<>();
    private static final ExecutorService executor = Executors.newFixedThreadPool(MAX_PARALLEL);
    private static final Handler mainHandler = new Handler(Looper.getMainLooper());

    // Installs finished so far, so a screen that was away can tell whether its list is out of date.
    public static volatile int installedCount = 0;

    private ContentDownloads() {}

    public static synchronized Task get(String url) {
        return url != null ? tasks.get(url) : null;
    }

    /** Finished tasks whose result the Contents screen has not shown yet (it may have been closed meanwhile). */
    public static synchronized List<Task> getUnshownResults() {
        List<Task> finished = new ArrayList<>();
        for (Task task : tasks.values()) if (!task.isActive() && !task.resultShown) finished.add(task);
        return finished;
    }

    public static synchronized List<Task> getActiveTasks() {
        List<Task> active = new ArrayList<>();
        for (Task task : tasks.values()) if (task.isActive()) active.add(task);
        return active;
    }

    // Stops a download; an install already under way is left to finish (a half-extracted package is worse).
    public static void cancel(String url) {
        Task task = get(url);
        if (task != null && task.state == State.DOWNLOADING) task.cancelled = true;
    }

    public static void addListener(Listener listener) {
        listeners.add(listener);
    }

    public static void removeListener(Listener listener) {
        listeners.remove(listener);
    }

    /** Starts downloading and installing a catalog entry; returns null, or why it was not started. */
    public static String start(Context context, ContentProfile profile) {
        if (profile == null || profile.remoteUrl == null) return "This entry has no download address.";
        if (profile.installedAs != null)
            return profile.verName + " is already installed. Remove it first (menu ⋮ → Remove) to install it again.";
        final Context appContext = context.getApplicationContext();
        final Task task;
        synchronized (ContentDownloads.class) {
            Task existing = tasks.get(profile.remoteUrl);
            if (existing != null && existing.isActive()) return profile.verName + " is already being downloaded.";
            task = new Task(profile.remoteUrl, profile.verName != null ? profile.verName : "Component");
            tasks.put(profile.remoteUrl, task);
        }

        ContextCompat.startForegroundService(appContext, new Intent(appContext, ContentDownloadService.class));
        executor.execute(() -> run(appContext, task));
        return null;
    }

    // Work folders of downloads running now (here and in WineDownloader), which the startup cleanup leaves alone.
    // Taking one and moving one aside both hold this lock, so they cannot race.
    private static final java.util.Set<String> workDirsInUse = new java.util.HashSet<>();
    public static final String TRASH_PREFIX = ".trash-";

    /** A new work folder for a download of url, in the app's files (the cache is cleared by the Contents screen). */
    public static File claimWorkDir(Context context, String url) {
        File workDir = new File(context.getFilesDir(), "content_downloads/" + Integer.toHexString(url.hashCode()) + "_" + System.nanoTime());
        synchronized (workDirsInUse) {
            workDirsInUse.add(workDir.getName());
        }
        return workDir;
    }

    /** Deletes a work folder from claimWorkDir and lets it go. */
    public static void releaseWorkDir(File workDir) {
        FileUtils.delete(workDir);
        synchronized (workDirsInUse) {
            workDirsInUse.remove(workDir.getName());
        }
    }

    /** For the startup cleanup: moves a work folder nobody is using aside in one rename. Returns it, or null. */
    public static File moveWorkDirAside(File workDir) {
        synchronized (workDirsInUse) {
            if (workDirsInUse.contains(workDir.getName())) return null;
            File trash = new File(workDir.getParentFile(), TRASH_PREFIX + workDir.getName());
            return workDir.renameTo(trash) ? trash : null;
        }
    }

    private static void run(Context context, Task task) {
        File workDir = claimWorkDir(context, task.url);
        File archive = new File(workDir, "package");
        File stagingDir = new File(workDir, "staging");
        workDir.mkdirs();
        try {
            boolean downloaded = Downloader.downloadFile(task.url, archive, new Downloader.DownloadProgressListener() {
                @Override
                public void onProgress(long currentBytes, long totalBytes, int percent, float speedMBs) {
                    task.currentBytes = currentBytes;
                    task.totalBytes = totalBytes;
                    task.percent = percent;
                    task.speedMBs = speedMBs;
                }

                @Override
                public boolean isCancelled() {
                    return task.cancelled;
                }
            });
            if (task.cancelled) {
                finish(task, State.FAILED, "Cancelled " + task.name, null);
                return;
            }
            if (!downloaded) {
                String why = Downloader.getLastError();
                finish(task, State.FAILED, task.name + " not downloaded", why != null ? why : "The download failed for an unknown reason.");
                return;
            }

            task.state = State.INSTALLING;
            ContentsManager manager = new ContentsManager(context);
            final String[] error = {null};
            final ContentProfile[] installed = {null};
            ContentsManager.OnInstallFinishedCallback finished = new ContentsManager.OnInstallFinishedCallback() {
                @Override
                public void onFailed(ContentsManager.InstallFailedReason reason, Exception e) {
                    error[0] = ContentsManager.describeFailure(reason, e);
                }

                @Override
                public void onSucceed(ContentProfile profile) {
                    installed[0] = profile;
                }
            };
            manager.extraContentFile(Uri.parse(archive.getAbsolutePath()), stagingDir, Uri.parse(task.url).getLastPathSegment(), new ContentsManager.OnInstallFinishedCallback() {
                @Override
                public void onFailed(ContentsManager.InstallFailedReason reason, Exception e) {
                    error[0] = ContentsManager.describeFailure(reason, e);
                }

                @Override
                public void onSucceed(ContentProfile profile) {
                    if (profile.installedDirect)
                        installed[0] = profile;
                    else
                        manager.finishInstallContent(profile, stagingDir, finished);
                }
            });

            if (installed[0] != null) {
                // Its catalog row shows it as installed from now on, whatever name the package gave itself.
                manager.rememberInstalledFrom(task.url, installed[0].installDir);
                finish(task, State.DONE, installed[0].alreadyInstalled ? task.name + " was already installed" : "Installed " + task.name, null);
            } else {
                finish(task, State.FAILED, task.name + " not installed", error[0] != null ? error[0] : "Unable to install content");
            }
        } catch (Exception e) {
            finish(task, State.FAILED, task.name + " not installed", com.winlator.cmod.core.ErrorReport.describe(e));
        } finally {
            releaseWorkDir(workDir);
        }
    }

    private static void finish(Task task, State state, String message, String detail) {
        task.message = message;
        task.detail = detail;
        task.state = state;
        if (state == State.DONE) installedCount++;
        mainHandler.post(() -> {
            for (Listener listener : listeners) listener.onTaskFinished(task);
        });
    }
}
