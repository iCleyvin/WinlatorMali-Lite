package com.winlator.cmod.perf.root;

import android.content.Context;
import android.util.Log;

import com.winlator.cmod.container.Container;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Per-container tuning that needs root: a top speed for each group of CPU cores, a lowest GPU speed and the
 * uclamp boost of the app in front. Each value is only written while the game is in front: the values found
 * before are kept in a restore script, run when the game pauses or stops, or on the next start if the app
 * died with them in place. Nothing is assumed about the phone: the core groups, speeds and GPU levels are
 * read from it.
 */
public final class RootTuning {
    private static final String TAG = "RootTuning";

    public static final String EXTRA_CPU_CAPS = "rootCpuCaps";      // "policy0:1500000,policy6:1500000" (kHz)
    public static final String EXTRA_GPU_FLOOR = "rootGpuFloor";    // kHz, empty = no floor
    public static final String EXTRA_UCLAMP_MIN = "rootUclampMin";  // percent, empty = leave as it is

    private static final String CPUFREQ = "/sys/devices/system/cpu/cpufreq";
    private static final String MTK_GPU_FLOOR = "/sys/kernel/ged/hal/custom_boost_gpu_freq";
    private static final String UCLAMP_MIN = "/dev/cpuctl/top-app/cpu.uclamp.min";
    private static final String RESTORE_NAME = "root_tuning_original.txt";
    private static final Pattern RESTORABLE_PATH = Pattern.compile(
        "/sys/devices/system/cpu/cpufreq/policy\\d+/scaling_max_freq|/sys/kernel/ged/hal/custom_boost_gpu_freq"
        + "|/sys/class/devfreq/[A-Za-z0-9._:-]+/min_freq|/dev/cpuctl/top-app/cpu\\.uclamp\\.min");
    private static final Pattern NUMBER = Pattern.compile("\\d{1,12}(\\.\\d{1,4})?");
    private static final Pattern MTK_LEVEL = Pattern.compile("\\[(\\d+)\\]\\s*freq\\s*[:=]\\s*(\\d+)");

    private static final ExecutorService WORKER = Executors.newSingleThreadExecutor();
    private static volatile Profile current;
    private static Process keeper;  // only touched on WORKER

    private RootTuning() {}

    // ---- What the phone offers ----

    public static final class CpuPolicy {
        public final String name;    // policy0
        public final String cpus;    // "0 1 2 3 4 5"
        public final int[] freqs;    // kHz, fastest first

        CpuPolicy(String name, String cpus, int[] freqs) {
            this.name = name;
            this.cpus = cpus;
            this.freqs = freqs;
        }
    }

    /** The core groups and their speeds. Readable without root. */
    public static List<CpuPolicy> cpuPolicies() {
        List<CpuPolicy> list = new ArrayList<>();
        File[] dirs = new File(CPUFREQ).listFiles((d, n) -> n.startsWith("policy"));
        if (dirs == null) return list;
        Arrays.sort(dirs, (a, b) -> Integer.compare(number(a.getName()), number(b.getName())));
        for (File dir : dirs) {
            int[] freqs = parseInts(read(new File(dir, "scaling_available_frequencies")));
            if (freqs.length == 0) continue;
            Arrays.sort(freqs);
            reverse(freqs);
            list.add(new CpuPolicy(dir.getName(), read(new File(dir, "related_cpus")).trim(), freqs));
        }
        return list;
    }

    public static final class Extras {
        public final String gpuKind;          // "mtk", "devfreq" or null
        public final String gpuPath;          // file written for the floor
        public final int[] gpuFreqs;          // kHz, fastest first
        public final int[] gpuIndices;        // MediaTek level of each speed
        public final boolean uclamp;

        Extras(String gpuKind, String gpuPath, int[] gpuFreqs, int[] gpuIndices, boolean uclamp) {
            this.gpuKind = gpuKind;
            this.gpuPath = gpuPath;
            this.gpuFreqs = gpuFreqs;
            this.gpuIndices = gpuIndices;
            this.uclamp = uclamp;
        }
    }

    /** The GPU levels and uclamp, which only root can read. Blocks; returns null if root was refused. */
    public static Extras discoverExtras() {
        String out = RootShell.run(
            "f=" + MTK_GPU_FLOOR + "\n" +
            "if [ -w $f ]; then for t in /proc/gpufreqv2/gpu_working_opp_table /proc/gpufreq/gpufreq_opp_dump; do\n" +
            "  [ -r $t ] && { echo \"mtk $f\"; cat $t; break; }; done; fi\n" +
            "for d in /sys/class/devfreq/*; do case \"${d##*/}\" in *gpu*|*mali*|*kgsl*|*pvr*|*sgx*)\n" +
            "  [ -w $d/min_freq ] && [ -r $d/available_frequencies ] && echo \"devfreq $d/min_freq $(cat $d/available_frequencies)\";; esac; done\n" +
            "[ -w " + UCLAMP_MIN + " ] && echo uclamp\n" +
            "echo end");
        if (out == null) return null;
        String kind = null, path = null;
        List<int[]> levels = new ArrayList<>();
        boolean uclamp = false;
        for (String line : out.split("\n")) {
            line = line.trim();
            if (line.startsWith("mtk ") && kind == null) {
                kind = "mtk";
                path = line.substring(4).trim();
            } else if (line.startsWith("devfreq ") && kind == null) {
                String[] parts = line.split("\\s+");
                kind = "devfreq";
                path = parts[1];
                for (int i = 2; i < parts.length; i++) {
                    try { levels.add(new int[]{(int) (Long.parseLong(parts[i]) / 1000), -1}); } catch (NumberFormatException ignored) {}
                }
            } else if (line.equals("uclamp")) {
                uclamp = true;
            } else if ("mtk".equals(kind)) {
                Matcher m = MTK_LEVEL.matcher(line);
                if (m.find()) levels.add(new int[]{Integer.parseInt(m.group(2)), Integer.parseInt(m.group(1))});
            }
        }
        levels.sort((a, b) -> Integer.compare(b[0], a[0]));
        int[] freqs = new int[levels.size()];
        int[] indices = new int[levels.size()];
        for (int i = 0; i < levels.size(); i++) { freqs[i] = levels.get(i)[0]; indices[i] = levels.get(i)[1]; }
        if (freqs.length == 0) { kind = null; path = null; }
        return new Extras(kind, path, freqs, indices, uclamp);
    }

    // ---- What a container asks for ----

    public static final class Profile {
        final Map<String, Integer> cpuCaps;  // policy -> kHz
        final int gpuFloorKhz;               // 0 = no floor
        final int uclampMin;                 // -1 = leave as it is

        Profile(Map<String, Integer> cpuCaps, int gpuFloorKhz, int uclampMin) {
            this.cpuCaps = cpuCaps;
            this.gpuFloorKhz = gpuFloorKhz;
            this.uclampMin = uclampMin;
        }

        public boolean isEmpty() {
            return cpuCaps.isEmpty() && gpuFloorKhz <= 0 && uclampMin < 0;
        }

        public static Profile from(Container container) {
            Map<String, Integer> caps = parseCpuCaps(container != null ? container.getExtra(EXTRA_CPU_CAPS) : "");
            int gpu = container != null ? parseInt(container.getExtra(EXTRA_GPU_FLOOR), 0) : 0;
            int uclamp = container != null ? parseInt(container.getExtra(EXTRA_UCLAMP_MIN), -1) : -1;
            return new Profile(caps, gpu, uclamp);
        }
    }

    public static Map<String, Integer> parseCpuCaps(String value) {
        Map<String, Integer> caps = new LinkedHashMap<>();
        if (value == null) return caps;
        for (String item : value.split(",")) {
            String[] kv = item.split(":");
            if (kv.length == 2 && kv[0].matches("policy\\d+")) {
                int khz = parseInt(kv[1], 0);
                if (khz > 0) caps.put(kv[0], khz);
            }
        }
        return caps;
    }

    public static String formatCpuCaps(Map<String, Integer> caps) {
        StringBuilder sb = new StringBuilder();
        for (Map.Entry<String, Integer> e : caps.entrySet()) {
            if (sb.length() > 0) sb.append(',');
            sb.append(e.getKey()).append(':').append(e.getValue());
        }
        return sb.toString();
    }

    // ---- Applying and undoing ----

    /** The container about to run; its values are applied by apply() and undone by restore(). */
    public static void setProfile(Container container) {
        current = Profile.from(container);
    }

    public static void apply(Context context) {
        Profile profile = current;
        if (context == null || profile == null || profile.isEmpty() || !RootShell.hasSu()) return;
        final File restore = new File(context.getFilesDir(), RESTORE_NAME);
        WORKER.execute(() -> applyNow(profile, restore));
    }

    public static void restore(Context context) {
        if (context == null) return;
        final File restore = new File(context.getFilesDir(), RESTORE_NAME);
        WORKER.execute(() -> restoreNow(restore));
    }

    /** Undoes values left in place by a session that ended without restoring them. */
    public static void restoreLeftover(Context context) {
        if (context != null && new File(context.getFilesDir(), RESTORE_NAME).exists()) restore(context);
    }

    private static void applyNow(Profile profile, File restore) {
        StringBuilder sh = new StringBuilder();
        // Read what the phone has now, once per session, as plain "path value" lines. They are saved as data and
        // checked again before restoring: nothing the app (or a Windows program running as the app) can write is
        // ever run by root.
        boolean saveOriginal = !restore.exists();
        if (saveOriginal) {
            sh.append("for f in ").append(CPUFREQ).append("/policy*/scaling_max_freq ").append(MTK_GPU_FLOOR)
              .append(" /sys/class/devfreq/*/min_freq ").append(UCLAMP_MIN).append("; do\n")
              .append("  [ -w \"$f\" ] && echo \"saved $f $(cat \"$f\")\"\n")
              .append("done\n");
        }
        Map<String, String> targets = new LinkedHashMap<>();
        for (Map.Entry<String, Integer> e : profile.cpuCaps.entrySet()) {
            targets.put(CPUFREQ + "/" + e.getKey() + "/scaling_max_freq", String.valueOf(e.getValue()));
        }
        if (profile.gpuFloorKhz > 0) {
            Extras extras = discoverExtras();
            if (extras != null && extras.gpuKind != null) {
                int i = nearest(extras.gpuFreqs, profile.gpuFloorKhz);
                targets.put(extras.gpuPath, "mtk".equals(extras.gpuKind) ? String.valueOf(extras.gpuIndices[i]) : String.valueOf((long) extras.gpuFreqs[i] * 1000));
            }
        }
        if (profile.uclampMin >= 0) targets.put(UCLAMP_MIN, String.valueOf(profile.uclampMin));
        StringBuilder keep = new StringBuilder("while :; do\n");
        for (Map.Entry<String, String> t : targets.entrySet()) {
            sh.append("echo ").append(t.getValue()).append(" > ").append(t.getKey()).append('\n');
            // Vendor power services put their own limits back (MediaTek's on every activity start and touch boost),
            // so the values are checked again every 2 s while the game is in front. Builtins only: no process per check.
            keep.append("  read v < ").append(t.getKey()).append("; [ \"${v%%.*}\" = ").append(t.getValue())
                .append(" ] || echo ").append(t.getValue()).append(" > ").append(t.getKey()).append('\n');
        }
        keep.append("  read -t 2 x; [ $? -gt 128 ] || exit 0\ndone");
        sh.append("true");
        String out = RootShell.run(sh.toString());
        if (out == null) {
            Log.w(TAG, "Could not apply the root tuning (root refused?)");
            return;
        }
        if (saveOriginal) {
            StringBuilder saved = new StringBuilder();
            for (String line : out.split("\n")) {
                String[] parts = line.trim().split("\\s+");
                if (parts.length == 3 && parts[0].equals("saved") && isRestorable(parts[1], parts[2])) {
                    saved.append(parts[1]).append(' ').append(parts[2]).append('\n');
                }
            }
            try {
                Files.write(restore.toPath(), saved.toString().getBytes(StandardCharsets.UTF_8));
            } catch (Exception e) {
                Log.w(TAG, "Could not keep the original values: " + e.getMessage());
            }
        }
        RootShell.stop(keeper);
        keeper = targets.isEmpty() ? null : RootShell.start(keep.toString());
        Log.d(TAG, "Root tuning applied");
    }

    private static void restoreNow(File restore) {
        RootShell.stop(keeper);
        keeper = null;
        if (!restore.exists()) return;
        StringBuilder sh = new StringBuilder();
        try {
            for (String line : new String(Files.readAllBytes(restore.toPath()), StandardCharsets.UTF_8).split("\n")) {
                String[] parts = line.trim().split("\\s+");
                if (parts.length == 2 && isRestorable(parts[0], parts[1])) {
                    sh.append("echo ").append(parts[1]).append(" > ").append(parts[0]).append('\n');
                }
            }
        } catch (Exception e) {
            Log.w(TAG, "Could not read the original values: " + e.getMessage());
        }
        sh.append("true");
        if (RootShell.run(sh.toString()) == null) {
            Log.w(TAG, "Could not restore the root tuning");
            return;
        }
        restore.delete();
        Log.d(TAG, "Root tuning restored");
    }

    /** Only the files this class changes, and only plain numbers, may be written back. */
    private static boolean isRestorable(String path, String value) {
        return RESTORABLE_PATH.matcher(path).matches() && NUMBER.matcher(value).matches();
    }

    // ---- Helpers ----

    public static String formatKhz(int khz) {
        if (khz < 1000000) return (khz / 1000) + " MHz";
        String ghz = String.format(Locale.US, "%.2f", khz / 1000000.0).replaceAll("0+$", "").replaceAll("\\.$", "");
        return ghz + " GHz";
    }

    private static int nearest(int[] values, int target) {
        int best = 0;
        for (int i = 1; i < values.length; i++) {
            if (Math.abs(values[i] - target) < Math.abs(values[best] - target)) best = i;
        }
        return best;
    }

    private static String read(File file) {
        try {
            return new String(Files.readAllBytes(file.toPath()), StandardCharsets.UTF_8);
        } catch (Exception e) {
            return "";
        }
    }

    private static int[] parseInts(String text) {
        List<Integer> values = new ArrayList<>();
        for (String token : text.trim().split("\\s+")) {
            try { values.add(Integer.parseInt(token)); } catch (NumberFormatException ignored) {}
        }
        int[] out = new int[values.size()];
        for (int i = 0; i < out.length; i++) out[i] = values.get(i);
        return out;
    }

    private static void reverse(int[] a) {
        for (int i = 0, j = a.length - 1; i < j; i++, j--) { int t = a[i]; a[i] = a[j]; a[j] = t; }
    }

    private static int number(String name) {
        try { return Integer.parseInt(name.replaceAll("\\D", "")); } catch (NumberFormatException e) { return 0; }
    }

    private static int parseInt(String value, int fallback) {
        try { return value == null || value.isEmpty() ? fallback : Integer.parseInt(value.trim()); } catch (NumberFormatException e) { return fallback; }
    }

}
