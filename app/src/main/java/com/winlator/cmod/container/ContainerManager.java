package com.winlator.cmod.container;

import android.content.Context;
import android.os.Handler;
import android.os.Looper;
import android.util.Log;

import com.winlator.cmod.R;
import com.winlator.cmod.contents.ContentsManager;
import com.winlator.cmod.core.Callback;
import com.winlator.cmod.core.FileUtils;
import com.winlator.cmod.core.MSLink;
import com.winlator.cmod.core.OnExtractFileListener;
import com.winlator.cmod.core.TarCompressorUtils;
import com.winlator.cmod.core.WineInfo;
import com.winlator.cmod.xenvironment.ImageFs;

import java.util.Arrays;
import java.util.List;

import org.json.JSONException;
import org.json.JSONObject;

import java.io.File;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.concurrent.Executors;

public class ContainerManager {
    private final ArrayList<Container> containers = new ArrayList<>();
    private final File homeDir;
    private final Context context;

    private boolean isInitialized = false; // New flag to track initialization

    public ContainerManager(Context context) {
        this.context = context;
        File rootDir = ImageFs.find(context).getRootDir();
        homeDir = new File(rootDir, "home");
        loadContainers();
        isInitialized = true;
    }

    // Check if the ContainerManager is fully initialized
    public boolean isInitialized() {
        return isInitialized;
    }

    public ArrayList<Container> getContainers() {
        return containers;
    }

    public void loadContainers() {
        containers.clear();

        File[] files = homeDir.listFiles();
        if (files != null) {
            for (File file : files) {
                if (file.isDirectory() && file.getName().startsWith(ImageFs.USER + "-")) {
                    int id = -1;
                    try {
                        id = Integer.parseInt(file.getName().replace(ImageFs.USER + "-", ""));

                        Container container = new Container(id, this);
                        container.setRootDir(new File(homeDir, ImageFs.USER + "-" + container.id));

                        File configFile = container.getConfigFile();
                        if (configFile.exists()) {
                            String configStr = FileUtils.readString(configFile);
                            if (configStr != null && !configStr.isEmpty()) {
                                JSONObject data = new JSONObject(configStr);
                                container.loadData(data);
                                containers.add(container);
                            }
                        } else {
                            // Clean up directory if it's empty or has no config
                            File[] contents = file.listFiles();
                            if (contents == null || contents.length == 0) {
                                file.delete();
                            }
                        }
                    } catch (Exception e) {}
                }
            }
        }
        containers.sort(Comparator.comparingInt(c -> c.id));
    }


    public Context getContext() {
        return context;
    }


    public void activateContainer(Container container) {
        container.setRootDir(new File(homeDir, ImageFs.USER+"-"+container.id));
        File file = new File(homeDir, ImageFs.USER);
        file.delete();
        FileUtils.symlink("./"+ImageFs.USER+"-"+container.id, file.getPath());
    }

    // Winlator Mali Lite: why the last createContainer returned null, shown to the player by the caller.
    private volatile String lastError;

    /** Why the last container creation failed, or null. */
    public String getLastError() {
        return lastError;
    }

    public void createContainerAsync(final JSONObject data, ContentsManager contentsManager, Callback<Container> callback) {
        final Handler handler = new Handler();
        Executors.newSingleThreadExecutor().execute(() -> {
            final Container container = createContainer(data, contentsManager);
            handler.post(() -> callback.call(container));
        });
    }

    public void duplicateContainerAsync(Container container, Runnable callback) {
        final Handler handler = new Handler();
        Executors.newSingleThreadExecutor().execute(() -> {
            duplicateContainer(container);
            handler.post(callback);
        });
    }

    public void removeContainerAsync(Container container, Runnable callback) {
        final Handler handler = new Handler();
        Executors.newSingleThreadExecutor().execute(() -> {
            removeContainer(container);
            handler.post(callback);
        });
    }

    // Winlator Mali Lite: a container is built in ".creating-xuser-<id>" and only renamed to "xuser-<id>" once it is
    // complete, settings file included. A creation cut short (the app closed, the phone died) leaves only a staging
    // folder, which the next start removes (StartupCleanup), and never a half-made container in the list.
    public static final String STAGING_PREFIX = ".creating-";
    // Written next to a staging folder (".creating-xuser-N.done") once its settings file is in, just before the folder
    // is moved into place: only a staging folder with it is a finished container. A ".container" inside proves
    // nothing, since a copy brings the original's in its first second; and being outside the folder, no copy of a
    // container can ever carry the marker along.
    public static final String DONE_SUFFIX = ".done";
    // What the startup cleanup moves a leftover to before deleting it, so nobody can start using it meanwhile.
    public static final String TRASH_PREFIX = ".trash-";
    // Staging folders being written by this process, which the cleanup must not touch. Every check-and-act on staging
    // folders (taking an id, recovering, moving one aside) holds this lock, so none of them can race another.
    private static final java.util.Set<String> stagingInUse = new java.util.HashSet<>();

    public static boolean isStagingInUse(String name) {
        synchronized (stagingInUse) {
            return stagingInUse.contains(name);
        }
    }

    private static File doneMarker(File stagingDir) {
        return new File(stagingDir.getParentFile(), stagingDir.getName() + DONE_SUFFIX);
    }

    /** Whether a staging folder is a finished container that only missed its final move. */
    public static boolean isStagingDone(File stagingDir) {
        return doneMarker(stagingDir).isFile() && stagingDir.isDirectory() && new File(stagingDir, ".container").isFile();
    }

    /**
     * For the startup cleanup: moves a staging folder nobody is using out of the way in one rename, so it can be
     * deleted slowly without a new creation picking the same path. Returns the moved folder, or null when it is in use
     * or could not be moved.
     */
    public static File moveStagingAside(File stagingDir) {
        synchronized (stagingInUse) {
            if (stagingInUse.contains(stagingDir.getName())) return null;
            File trash = new File(stagingDir.getParentFile(), TRASH_PREFIX + stagingDir.getName() + "-" + System.nanoTime());
            if (!stagingDir.renameTo(trash)) return null;
            doneMarker(stagingDir).delete();
            return trash;
        }
    }

    /** For the startup cleanup: puts a finished staging folder in place. Returns why not, or null. */
    public static String recoverStaging(File stagingDir, File containerDir) {
        synchronized (stagingInUse) {
            if (stagingInUse.contains(stagingDir.getName())) return stagingDir + " is in use.";
            if (containerDir.exists()) return containerDir + " is already there.";
            if (!stagingDir.renameTo(containerDir)) return "Could not move " + stagingDir + " to " + containerDir + ".";
            doneMarker(stagingDir).delete();
            return null;
        }
    }

    /** For the startup cleanup: a done marker whose staging folder is gone (moved into place just before a crash). */
    public static boolean removeStaleDoneMarker(File marker) {
        synchronized (stagingInUse) {
            String stagingName = marker.getName().substring(0, marker.getName().length() - DONE_SUFFIX.length());
            File stagingDir = new File(marker.getParentFile(), stagingName);
            if (stagingInUse.contains(stagingName) || stagingDir.exists()) return false;
            return marker.delete();
        }
    }

    public File getHomeDir() {
        return homeDir;
    }

    private String freeSpaceNote() {
        return " (free space: " + com.winlator.cmod.core.StringUtils.formatBytes(homeDir.getUsableSpace()) + ")";
    }

    // Takes a free id and its staging folder in one step, under the lock: two creations, or a creation and the startup
    // cleanup, can never get the same folder.
    private File beginStaging() {
        File stagingDir;
        synchronized (stagingInUse) {
            int id = getNextContainerId();
            stagingDir = new File(homeDir, STAGING_PREFIX + ImageFs.USER + "-" + id);
            stagingInUse.add(stagingDir.getName());
            // A marker left from an earlier container with this id would make this one look finished: gone first.
            doneMarker(stagingDir).delete();
        }
        // A leftover with this name is not a finished container (getNextContainerId skips those): nobody needs it.
        if (stagingDir.exists() && !FileUtils.delete(stagingDir)) {
            lastError = "Could not remove the leftover " + stagingDir + freeSpaceNote();
            return stagingDir;
        }
        if (!stagingDir.mkdirs()) {
            lastError = "Could not create the folder " + stagingDir + freeSpaceNote();
            return stagingDir;
        }
        return stagingDir;
    }

    private static int idOf(File stagingDir) {
        return Integer.parseInt(stagingDir.getName().substring((STAGING_PREFIX + ImageFs.USER + "-").length()));
    }

    // Writes the settings file in the staging folder, then moves the folder into place in one step.
    private boolean finishStaging(Container container, File stagingDir, File containerDir) {
        String problem = container.writeData();
        if (problem != null) {
            lastError = "Could not write the container's settings file: " + problem;
            return false;
        }
        if (containerDir.exists()) {
            lastError = containerDir + " already exists, so the new container was not put there.";
            return false;
        }
        File marker = doneMarker(stagingDir);
        problem = FileUtils.writeStringAtomically(marker, "");
        if (problem != null) {
            lastError = "Could not finish the container: " + problem;
            return false;
        }
        if (!stagingDir.renameTo(containerDir)) {
            marker.delete();
            lastError = "Could not move " + stagingDir + " to " + containerDir;
            return false;
        }
        marker.delete();
        container.setRootDir(containerDir);
        // The prefix's drive links come from the pattern's author (upstream's /data/data/com.winlator.cmod/...) or were
        // left out by the copy; they are rebuilt at every launch, and from here on they are this app's from the start.
        com.winlator.cmod.core.WineUtils.createDosdevicesSymlinks(container);
        return true;
    }

    private void endStaging(File stagingDir) {
        if (stagingDir == null) return;
        if (stagingDir.exists() && !FileUtils.delete(stagingDir))
            Log.e("ContainerManager", "Could not remove " + stagingDir + "; it is removed at the next start");
        synchronized (stagingInUse) {
            if (!stagingDir.exists()) doneMarker(stagingDir).delete();
            stagingInUse.remove(stagingDir.getName());
        }
    }

    private Container createContainer(JSONObject data, ContentsManager contentsManager) {
        lastError = null;
        // This creation's own list of the layer's files left out (told once it is done).
        List<String> layerWarnings = new ArrayList<>();
        File stagingDir = null;
        try {
            stagingDir = beginStaging();
            if (lastError != null) return null;
            int id = idOf(stagingDir);
            data.put("id", id);

            if (!data.has("name")) {
                data.put("name", getNextDefaultContainerName());
            }

            File containerDir = new File(homeDir, ImageFs.USER+"-"+id);

            Container container = new Container(id, this);
            container.setRootDir(stagingDir);
            container.loadData(data);

            container.setWineVersion(data.getString("wineVersion"));

            if (!extractContainerPatternFile(container, container.getWineVersion(), contentsManager, stagingDir, null, layerWarnings)) {
                return null;
            }

            // As in Bannerlator: run as administrator (UAC off), so installers and tools that check the elevation
            // token don't refuse to run; Wine leaves EnableLUA=1 in most prefixPacks.
            try (com.winlator.cmod.core.WineRegistryEditor registryEditor = new com.winlator.cmod.core.WineRegistryEditor(new File(stagingDir, ".wine/system.reg"))) {
                registryEditor.setCreateKeyIfNotExist(true);
                registryEditor.setDwordValue("Software\\Microsoft\\Windows\\CurrentVersion\\Policies\\System", "EnableLUA", 0);
                String problem = registryEditor.commit();
                if (problem != null) {
                    lastError = "Could not edit the new container's registry: " + problem + freeSpaceNote();
                    return null;
                }
            }

            if (!finishStaging(container, stagingDir, containerDir)) return null;
            loadContainers();
            // Created, but some of the layer's files were left out (links out of it): said, not hidden.
            if (!layerWarnings.isEmpty())
                com.winlator.cmod.core.ErrorReport.report(context, "Container created without some Wine files",
                    "These files of " + container.getWineVersion() + " were not copied into \"" + container.getName() + "\" because they are not safe to copy:\n"
                        + String.join("\n", layerWarnings.subList(0, Math.min(12, layerWarnings.size()))) + (layerWarnings.size() > 12 ? "\n..." : ""));
            return container;
        } catch (Exception e) {
            Log.e("ContainerManager", "Could not create the container", e);
            lastError = com.winlator.cmod.core.ErrorReport.describe(e) + freeSpaceNote();
        } finally {
            endStaging(stagingDir);
        }
        return null;
    }


    private void duplicateContainer(Container srcContainer) {
        lastError = null;
        File stagingDir = null;
        try {
            stagingDir = beginStaging();
            if (lastError != null) return;
            int id = idOf(stagingDir);
            File dstDir = new File(homeDir, ImageFs.USER + "-" + id);

            String problem = FileUtils.copyOrWhy(srcContainer.getRootDir(), stagingDir, file -> FileUtils.chmod(file, 0771),
                file -> isSessionState(srcContainer.getRootDir(), file));
            if (problem != null) {
                lastError = "Could not copy \"" + srcContainer.getName() + "\": " + problem + (problem.contains(" free)") ? "" : freeSpaceNote());
                return;
            }
            Container dstContainer = new Container(id, this);
            dstContainer.setRootDir(stagingDir);
            dstContainer.loadData(copiedSettings(srcContainer, id, srcContainer.getName() + " (" + context.getString(R.string._copy) + ")"));
            if (finishStaging(dstContainer, stagingDir, dstDir)) loadContainers();
        } catch (JSONException e) {
            lastError = "Could not copy the settings of \"" + srcContainer.getName() + "\": " + com.winlator.cmod.core.ErrorReport.describe(e);
        } finally {
            endStaging(stagingDir);
        }
    }

    /**
     * What a container holds only while a session runs: Wine's server folder (its socket and lock), which a session
     * that Android killed leaves behind. A copy of the container does not take it; the next session makes its own.
     */
    static boolean isSessionState(File containerRoot, File file) {
        return file.equals(new File(containerRoot, ".wine/.wineserver"));
    }

    /**
     * A duplicate's settings: all of the original's, as its .container holds them (a setting added later is not left
     * out), with only its own id and name. Nothing else in them names the container: its folder (xuser-N) is where it
     * is put, and extraData's marks say what was set up in the prefix, which is copied whole. A deep copy, so the two
     * containers never share one extraData object.
     */
    static JSONObject copiedSettings(Container srcContainer, int id, String name) throws JSONException {
        JSONObject data = new JSONObject(srcContainer.toJSON().toString());
        data.put("id", id);
        data.put("name", name);
        return data;
    }


    // The settings file goes last: until everything else is gone the container stays in the list, and the message
    // says exactly what could not be removed.
    private void removeContainer(Container container) {
        lastError = null;
        File root = container.getRootDir();
        File config = container.getConfigFile();
        String problem = null;
        File[] children = root.listFiles();
        if (children == null && root.exists()) problem = root + ": its contents could not be read";
        if (children != null) {
            for (File child : children) {
                if (child.getName().equals(config.getName())) continue;
                problem = FileUtils.deleteOrWhy(child);
                if (problem != null) break;
            }
        }
        if (problem == null) problem = FileUtils.deleteOrWhy(root);
        if (problem != null) {
            boolean kept = config.isFile();
            lastError = "Could not remove " + problem + ".\n" + (kept
                ? "\"" + container.getName() + "\" is still in the list with its settings, but some of its files may already be gone. Close any game using it and try again."
                : "Its settings are gone, so it is no longer in the list; the rest is in " + root + ".");
        }
        loadContainers();
    }

    public ArrayList<Shortcut> loadShortcuts() {
        ArrayList<Shortcut> shortcuts = new ArrayList<>();
        for (Container container : containers) {
            File desktopDir = container.getDesktopDir();
            ArrayList<File> files = new ArrayList<>();
            if (desktopDir.exists())
                files.addAll(Arrays.asList(desktopDir.listFiles()));
            if (files != null) {
                for (File file : files) {
                    String fileName = file.getName();
                    if (fileName.endsWith(".lnk")) {
                        String filePath = file.getPath();
                        File desktopFile = new File(filePath.substring(0, filePath.lastIndexOf(".")) + ".desktop");
                        if (!desktopFile.exists()) {
                            MSLink.createDesktopFile(file, context);
                            shortcuts.add(new Shortcut(container, desktopFile));
                        }
                    }
                    else if (fileName.endsWith(".desktop")) shortcuts.add(new Shortcut(container, file));
                }
            }
        }

        shortcuts.sort(Comparator.comparing(a -> a.name));
        return shortcuts;
    }

    public String getNextDefaultContainerName() {
        String baseName = context.getString(R.string.container) + "-";
        int number = 1;
        while (true) {
            String name = baseName + number;
            boolean exists = false;
            for (Container c : containers) {
                if (c.getName().equalsIgnoreCase(name)) {
                    exists = true;
                    break;
                }
            }
            if (!exists) return name;
            number++;
        }
    }

    public int getNextContainerId() {
        synchronized (stagingInUse) {
            return nextContainerId();
        }
    }

    private int nextContainerId() {
        int id = 1;
        while (true) {
            String stagingName = STAGING_PREFIX + ImageFs.USER + "-" + id;
            // A finished staging folder is a container still to be moved into place: keep its id. Checked before the
            // container folder, so a move happening right now is seen on one side or the other.
            boolean stagingTaken = isStagingInUse(stagingName) || isStagingDone(new File(homeDir, stagingName));
            File file = new File(homeDir, ImageFs.USER + "-" + id);
            if (!file.exists() && !stagingTaken) return id;
            
            // Check if it's a "ghost" directory (exists but no config)
            if (file.isDirectory()) {
                File configFile = new File(file, ".container");
                if (!configFile.exists()) {
                    // Only delete if it's truly empty. If it has files, we skip it to be safe.
                    File[] contents = file.listFiles();
                    if (contents == null || contents.length == 0) {
                        file.delete();
                        if (!stagingTaken) return id;
                    }
                }
            }
            id++;
        }
    }

    public Container getContainerById(int id) {
        for (Container container : containers) if (container.id == id) return container;
        return null;
    }

    // From Bannerlator: the Wine layer's PE files into the prefix. Creation never overwrites an existing file; the
    // in-place layer update (refreshCommonDlls) overwrites only files still carrying Wine's builtin marker.
    // Returns the files that could not be copied (empty when all were).
    private List<String> extractCommonDlls(WineInfo wineInfo, String srcName, String dstName, File containerDir, OnExtractFileListener onExtractFileListener, List<String> skipped) {
        List<String> failed = new ArrayList<>();
        if (wineInfo == null || wineInfo.path == null || wineInfo.path.isEmpty()) return failed;
        copyLayerDlls(new File(wineInfo.path), wineInfo.isArm64EC(), srcName, dstName, containerDir, false, onExtractFileListener, failed, skipped);
        return failed;
    }

    // Winlator Mali Lite: "failed" gets the files that could not be written (the caller fails: a prefix missing its
    // Wine's DLLs breaks in ways that are hard to trace); "skipped" gets the layer's files that are not safe to copy
    // (a link out of the layer, not a regular file), which are left out and reported, so a layer with one odd file
    // still makes a container. Nothing is skipped in silence.
    static int copyLayerDlls(File layerDir, boolean arm64ec, String srcName, String dstName, File containerDir, boolean overwriteBuiltins, OnExtractFileListener onExtractFileListener, List<String> failed, List<String> skipped) {
        File srcDir = new File(layerDir, "lib/wine/" + srcName);
        // The layer is a package: a folder on this path that is a link out of it (to "/", to "../../") is not read.
        if (srcDir.exists() && !com.winlator.cmod.core.PathSafety.isInside(layerDir, srcDir)) {
            failed.add(srcName + ": " + srcDir + " leads out of the Wine layer, refused");
            return 0;
        }

        // Links too, even broken ones: they are copied as their file or reported below, never dropped unseen.
        File[] srcfiles = srcDir.listFiles(file -> file.isFile() || FileUtils.isSymlink(file));
        if (srcfiles == null) return 0;

        int written = 0;
        for (File file : srcfiles) {
            String dllName = file.getName();
            if (dllName.equals("iexplore.exe") && arm64ec && srcName.equals("aarch64-windows")) {
                // Upstream puts the i386 build here; a layer without one simply has no iexplore.exe in system32.
                file = new File(layerDir, "lib/wine/i386-windows/iexplore.exe");
                if (!file.exists() && !FileUtils.isSymlink(file)) continue;
            }
            if (dllName.equals("tabtip.exe") || dllName.equals("icu.dll"))
                continue;
            File dstFile = new File(containerDir, ".wine/drive_c/windows/" + dstName + "/" + dllName);
            if (dstFile.exists()) {
                if (!overwriteBuiltins || !isWineBuiltinPe(dstFile)) continue;
            }
            if (onExtractFileListener != null) {
                dstFile = onExtractFileListener.onExtractFile(dstFile, 0);
                if (dstFile == null) continue;
            }
            // Resolved, every folder on the way included: what leads out of the layer is not copied.
            if (!com.winlator.cmod.core.PathSafety.isInside(layerDir, file)) {
                skipped.add(dstName + "/" + dllName + ": leads out of the Wine layer, not copied");
                continue;
            }
            // A layer's link to another of its own files is copied as that file.
            if (FileUtils.isSymlink(file)) {
                try {
                    file = file.getCanonicalFile();
                } catch (java.io.IOException e) {
                    // Left as the link: refused just below.
                }
            }
            if (FileUtils.isSymlink(file) || !file.isFile()) {
                skipped.add(dstName + "/" + dllName + ": not a regular file in the Wine layer, not copied");
                continue;
            }
            // The layer and the prefix both come from a package: no link in either is followed out of the container.
            List<String> problems = onExtractFileListener == null ? FileUtils.copyUntrusted(file, layerDir, dstFile, containerDir)
                : FileUtils.copy(file, dstFile) ? java.util.Collections.emptyList() : java.util.Collections.singletonList(dllName);
            if (problems.isEmpty()) written++;
            else failed.add(dstName + "/" + String.join(", ", problems));
        }
        return written;
    }

    /** Layer-update refresh of system32 + syswow64 from {@code layerDir}, as in Bannerlator. */
    public static int refreshCommonDlls(File layerDir, boolean arm64ec, File containerDir) {
        List<String> failed = new ArrayList<>();
        int written = copyLayerDlls(layerDir, arm64ec, arm64ec ? "aarch64-windows" : "x86_64-windows", "system32", containerDir, true, null, failed, failed);
        written += copyLayerDlls(layerDir, arm64ec, "i386-windows", "syswow64", containerDir, true, null, failed, failed);
        if (!failed.isEmpty())
            com.winlator.cmod.core.ErrorReport.addSessionProblem("Wine DLLs not updated in the container (" + failed.size() + "): "
                + String.join(", ", failed.subList(0, Math.min(8, failed.size()))) + (failed.size() > 8 ? "..." : "")
                + " (free space: " + com.winlator.cmod.core.StringUtils.formatBytes(containerDir.getUsableSpace()) + ")");
        return written;
    }

    /** True when {@code file} is a PE whose DOS stub carries winebuild's marker (a copy the layer itself produced). */
    public static boolean isWineBuiltinPe(File file) {
        byte[] head = new byte[256];
        int n;
        try (java.io.FileInputStream in = new java.io.FileInputStream(file)) {
            n = in.read(head);
        } catch (java.io.IOException e) {
            return false;
        }
        if (n < 64 || head[0] != 'M' || head[1] != 'Z') return false;
        String stub = new String(head, 0, n, java.nio.charset.StandardCharsets.ISO_8859_1);
        return stub.contains("Wine builtin DLL") || stub.contains("Wine placeholder DLL");
    }

    private void ensureWineRegistryExists(File containerDir) {
        File wineDir = new File(containerDir, ".wine");
        if (!wineDir.exists()) wineDir.mkdirs();

        File systemReg = new File(wineDir, "system.reg");
        if (!systemReg.exists() || systemReg.length() == 0) {
            FileUtils.writeString(systemReg, "WINE REGISTRY Version 2\n;; All keys relative to \\\\Machine\n\n#arch=win64\n\n");
        }

        File userReg = new File(wineDir, "user.reg");
        if (!userReg.exists() || userReg.length() == 0) {
            FileUtils.writeString(userReg, "WINE REGISTRY Version 2\n;; All keys relative to \\\\User\n\n#arch=win64\n\n");
        }

        File userDefReg = new File(wineDir, "userdef.reg");
        if (!userDefReg.exists() || userDefReg.length() == 0) {
            FileUtils.writeString(userDefReg, "WINE REGISTRY Version 2\n;; All keys relative to \\\\User\n\n#arch=win64\n\n");
        }

        File dosdevices = new File(wineDir, "dosdevices");
        if (!dosdevices.exists()) dosdevices.mkdirs();

        File driveC = new File(wineDir, "drive_c");
        if (!driveC.exists()) driveC.mkdirs();

        File windows = new File(driveC, "windows");
        if (!windows.exists()) windows.mkdirs();

        File system32 = new File(windows, "system32");
        if (!system32.exists()) system32.mkdirs();

        File syswow64 = new File(windows, "syswow64");
        if (!syswow64.exists()) syswow64.mkdirs();
    }

    // As in Bannerlator: the Wine/Proton layer's own prefix (a bundled <wineVersion>_container_pattern.tzst, else the
    // layer's prefixPack.txz), then that layer's PE files. No other version's pattern, no fabricated registry: a prefix
    // built from another Wine (or an arm64ec pattern under x86_64 Wine) misbehaves in ways that are hard to trace.
    // "skipped" gets the layer's files left out as not safe to copy; it belongs to the one creation that passes it.
    private boolean extractContainerPatternFile(Container container, String wineVersion, ContentsManager contentsManager, File containerDir, OnExtractFileListener onExtractFileListener, List<String> skipped) {
        WineInfo wineInfo = WineInfo.fromIdentifier(context, contentsManager, wineVersion);
        String containerPattern = wineVersion + "_container_pattern.tzst";
        // Each place a prefix can come from, with why it failed, so a failure names the real cause (a damaged
        // archive or a full disk, not only "missing").
        StringBuilder tried = new StringBuilder();
        boolean result = TarCompressorUtils.extract(TarCompressorUtils.Type.ZSTD, context, containerPattern, containerDir, onExtractFileListener);
        if (!result) tried.append("\n- ").append(TarCompressorUtils.getLastError());

        if (!result) {
            File containerPatternFile = new File(wineInfo.path + "/prefixPack.txz");
            result = TarCompressorUtils.extract(TarCompressorUtils.Type.XZ, containerPatternFile, containerDir);
            if (!result) tried.append("\n- ").append(TarCompressorUtils.getLastError());
        }
        // The same layer's own pattern as WineDownloader stores it next to a downloaded build.
        for (String name : new String[]{"prefixPack.tzst", "container_pattern.tzst"}) {
            File own = new File(wineInfo.path, name);
            if (!result && own.isFile()) {
                result = TarCompressorUtils.extract(TarCompressorUtils.Type.ZSTD, own, containerDir, onExtractFileListener);
                if (!result) tried.append("\n- ").append(TarCompressorUtils.getLastError());
            }
        }
        if (!result) lastError = "No usable Wine prefix for " + wineVersion + ". Tried:" + tried
                + "\nReinstall this Wine version from Contents, or pick another one." + freeSpaceNote();

        if (result) {
            List<String> failed;
            if (wineInfo.isArm64EC())
                failed = extractCommonDlls(wineInfo, "aarch64-windows", "system32", containerDir, onExtractFileListener, skipped); // arm64ec only
            else
                failed = extractCommonDlls(wineInfo, "x86_64-windows", "system32", containerDir, onExtractFileListener, skipped);

            failed.addAll(extractCommonDlls(wineInfo, "i386-windows", "syswow64", containerDir, onExtractFileListener, skipped));
            // A prefix missing some of its Wine's DLLs breaks in ways that are hard to trace: the creation fails instead.
            if (!failed.isEmpty()) {
                lastError = "Could not copy " + failed.size() + " of " + wineVersion + "'s DLLs into the container: "
                    + String.join(", ", failed.subList(0, Math.min(8, failed.size()))) + (failed.size() > 8 ? "..." : "") + freeSpaceNote();
                result = false;
            }
        }
        else Log.e("ContainerManager", "No prefix for " + wineVersion + ": neither " + containerPattern + " nor " + wineInfo.path + "/prefixPack.txz");

        return result;
    }

    public Container getContainerForShortcut(Shortcut shortcut) {
        // Search for the container by its ID
        for (Container container : containers) {
            if (container.id == shortcut.getContainerId()) {
                return container;
            }
        }
        return null;  // Return null if no matching container is found
    }

    // Utility method to run on UI thread
    private void runOnUiThread(Runnable action) {
        new Handler(Looper.getMainLooper()).post(action);
    }



}
