package com.winlator.cmod.perf.root;

import android.util.Log;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.TimeUnit;

/**
 * Runs shell scripts as root through su. Only phones that have su see the root options; everything here
 * blocks, so call it off the main thread.
 */
public final class RootShell {
    private static final String TAG = "RootShell";
    private static final String[] SU_DIRS = {"/system/bin", "/system/xbin", "/sbin", "/debug_ramdisk", "/su/bin", "/system_ext/bin", "/vendor/bin"};
    private static Boolean hasSu;

    private RootShell() {}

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

    /** Runs the script as root. Returns its output, or null when su is missing, refused or the script failed. */
    public static String run(String script) {
        if (!hasSu()) return null;
        Process process = null;
        try {
            process = new ProcessBuilder("su").start();
            try (OutputStream in = process.getOutputStream()) {
                in.write((script + "\nexit\n").getBytes(StandardCharsets.UTF_8));
            }
            String out = readAll(process.getInputStream());
            if (!process.waitFor(15, TimeUnit.SECONDS)) {
                Log.w(TAG, "su did not finish in time");
                return null;
            }
            if (process.exitValue() != 0) {
                Log.w(TAG, "su exited with " + process.exitValue());
                return null;
            }
            return out;
        } catch (Exception e) {
            Log.w(TAG, "su failed: " + e.getMessage());
            return null;
        } finally {
            if (process != null) process.destroy();
        }
    }

    /**
     * Starts a script as root that keeps running. Its stdin stays open: the script can wait on it with
     * "read -t" and ends when stop() closes it, or when the app dies and the pipe breaks.
     */
    public static Process start(String script) {
        if (!hasSu()) return null;
        try {
            return new ProcessBuilder("su", "-c", script)
                .redirectErrorStream(true)
                .redirectOutput(new File("/dev/null"))
                .start();
        } catch (Exception e) {
            Log.w(TAG, "su failed: " + e.getMessage());
            return null;
        }
    }

    public static void stop(Process process) {
        if (process == null) return;
        try {
            process.getOutputStream().close();
            if (!process.waitFor(3, TimeUnit.SECONDS)) process.destroy();
        } catch (Exception e) {
            process.destroy();
        }
    }

    private static String readAll(InputStream stream) throws java.io.IOException {
        ByteArrayOutputStream buffer = new ByteArrayOutputStream();
        byte[] chunk = new byte[4096];
        int n;
        while ((n = stream.read(chunk)) != -1) buffer.write(chunk, 0, n);
        return buffer.toString(StandardCharsets.UTF_8.name());
    }
}
