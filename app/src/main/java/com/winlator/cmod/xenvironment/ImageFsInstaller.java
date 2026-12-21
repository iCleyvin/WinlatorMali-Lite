package com.winlator.cmod.xenvironment;

import android.content.Context;

import androidx.appcompat.app.AppCompatActivity;

import com.winlator.cmod.MainActivity;
import com.winlator.cmod.R;
import com.winlator.cmod.SettingsFragment;
import com.winlator.cmod.container.Container;
import com.winlator.cmod.container.ContainerManager;
import com.winlator.cmod.contents.AdrenotoolsManager;
import com.winlator.cmod.core.AppUtils;
import com.winlator.cmod.core.DownloadProgressDialog;
import com.winlator.cmod.core.ErrorReport;
import com.winlator.cmod.core.FileUtils;
import com.winlator.cmod.core.PreloaderDialog;
import com.winlator.cmod.core.TarCompressorUtils;
import com.winlator.cmod.core.WineInfo;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.io.File;
import java.util.ArrayList;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;

public abstract class ImageFsInstaller {
    public static final byte LATEST_VERSION = 21;
    private static final AtomicBoolean isInstalling = new AtomicBoolean(false);

    private static void resetContainerImgVersions(Context context) {
        ContainerManager manager = new ContainerManager(context);
        for (Container container : manager.getContainers()) {
            String imgVersion = container.getExtra("imgVersion");
            String wineVersion = container.getWineVersion();
            if (!imgVersion.isEmpty() && WineInfo.isMainWineVersion(wineVersion) && Short.parseShort(imgVersion) <= 5) {
                container.putExtra("wineprefixNeedsUpdate", "t");
            }

            container.putExtra("imgVersion", null);
            container.saveData();
        }
    }

    /** Returns what could not be installed, one line each; empty when everything went in. */
    public static String installWineFromAssets(final MainActivity activity) {
        StringBuilder problems = new StringBuilder();
        String[] versions = activity.getResources().getStringArray(R.array.wine_entries);
        File rootDir = ImageFs.find(activity).getRootDir();
        for (String version : versions) {
            String assetName = version + ".tzst";
            try {
                java.io.InputStream is = activity.getAssets().open(assetName);
                is.close();
            } catch (Exception notBundled) {
                continue; // Only some Wine versions ship inside the APK; the rest are downloaded later.
            }
            File outFile = new File(rootDir, "/opt/" + version);
            outFile.mkdirs();
            if (!TarCompressorUtils.extract(TarCompressorUtils.Type.ZSTD, activity, assetName, outFile))
                problems.append(version).append(": ").append(TarCompressorUtils.getLastError()).append('\n');
        }
        return problems.toString();
    }

    /** Returns what could not be installed, one line each; empty when everything went in. */
    public static String installDriversFromAssets(final MainActivity activity) {
        StringBuilder problems = new StringBuilder();
        AdrenotoolsManager adrenotoolsManager = new AdrenotoolsManager(activity);
        String[] adrenotoolsAssetDrivers = activity.getResources().getStringArray(R.array.wrapper_graphics_driver_version_entries);

        for (String driver : adrenotoolsAssetDrivers) {
            // Drivers that are not built in are downloaded later; only a built-in one that fails to extract matters.
            if (!adrenotoolsManager.extractDriverFromResources(driver) && !isMissingAsset(TarCompressorUtils.getLastError()))
                problems.append(driver).append(": ").append(TarCompressorUtils.getLastError()).append('\n');
        }
        return problems.toString();
    }

    private static boolean isMissingAsset(String error) {
        return error == null || error.startsWith("The app has no built-in file");
    }

    public static void installFromAssets(final MainActivity activity) {
        if (!isInstalling.compareAndSet(false, true)) return;
        AppUtils.keepScreenOn(activity);
        ImageFs imageFs = ImageFs.find(activity);
        File rootDir = imageFs.getRootDir();

        SettingsFragment.resetEmulatorsVersion(activity);

        final DownloadProgressDialog dialog = new DownloadProgressDialog(activity);
        dialog.show(R.string.installing_system_files);
        Executors.newSingleThreadExecutor().execute(() -> {
            try {
                clearRootDir(rootDir);
                final byte compressionRatio = 30;
                final long contentLength = (long)(FileUtils.getSize(activity, "imagefs.tzst") * (100.0f / compressionRatio));
                AtomicLong totalSizeRef = new AtomicLong();

                boolean success = TarCompressorUtils.extract(TarCompressorUtils.Type.ZSTD, activity, "imagefs.tzst", rootDir, (file, size) -> {
                    if (size > 0) {
                        long totalSize = totalSizeRef.addAndGet(size);
                        final int progress = (int)(((float)totalSize / contentLength) * 100);
                        activity.runOnUiThread(() -> dialog.setProgress(progress));
                    }
                    return file;
                });

                if (success) {
                    String problems = installWineFromAssets(activity) + installDriversFromAssets(activity);
                    if (!imageFs.createImgVersionFile(LATEST_VERSION))
                        problems += activity.getString(R.string.error_imgversion_not_written, imageFs.getImgVersionFile().getPath()) + "\n";
                    FileUtils.symlink("libSDL2-2.0.so", new File(imageFs.getLibDir(), "libSDL2-2.0.so.0").getAbsolutePath());
                    resetContainerImgVersions(activity);
                    if (!problems.isEmpty())
                        ErrorReport.show(activity, activity.getString(R.string.error_install_partly_title), problems.trim() + "\n\n" + activity.getString(R.string.error_check_space_hint));
                }
                else ErrorReport.show(activity, activity.getString(R.string.unable_to_install_system_files),
                        TarCompressorUtils.getLastError() + "\n\n" + activity.getString(R.string.error_install_system_hint, com.winlator.cmod.core.StringUtils.formatBytes(rootDir.getUsableSpace())));
            } catch (Exception e) {
                ErrorReport.show(activity, activity.getString(R.string.unable_to_install_system_files), ErrorReport.describe(e)
                        + "\n\n" + activity.getString(R.string.error_install_system_hint, com.winlator.cmod.core.StringUtils.formatBytes(rootDir.getUsableSpace())));
            } finally {
                isInstalling.set(false);
                dialog.closeOnUiThread();
                activity.runOnUiThread(() -> {
                    if (!activity.isFinishing() && !activity.isDestroyed()) {
                        com.winlator.cmod.contents.WineDownloader.checkFirstLaunchWineSetup(activity);
                    }
                });
            }
        });
    }

    public static boolean installIfNeeded(final MainActivity activity) {
        if (isInstalling.get()) return true;
        ImageFs imageFs = ImageFs.find(activity);
        if (!imageFs.isValid() || imageFs.getVersion() < LATEST_VERSION) {
            installFromAssets(activity);
            return true;
        }
        return false;
    }

    private static void clearOptDir(File optDir) {
        File[] files = optDir.listFiles();
        if (files != null) {
            for (File file : files) {
                if (file.getName().equals("installed-wine")) continue;
                FileUtils.delete(file);
            }
        }
    }

    private static void clearRootDir(File rootDir) {
        if (rootDir.isDirectory()) {
            File[] files = rootDir.listFiles();
            if (files != null) {
                for (File file : files) {
                    if (file.isDirectory()) {
                        String name = file.getName();
                        if (name.equals("home")) {
                            continue;
                        }
                    }
                    FileUtils.delete(file);
                }
            }
        }
        else rootDir.mkdirs();
    }
}