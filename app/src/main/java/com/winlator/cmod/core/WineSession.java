package com.winlator.cmod.core;

import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.HashSet;
import java.util.Locale;
import java.util.Set;

/**
 * Tells when the game of a session is gone and only Wine's own pieces are left. Under Proton 9 the desktop then closes
 * by itself; under Proton 10 winhandler.exe, a server that never ends, keeps it open and the player is left with a
 * black screen (measured on the Pova with 9.0 and 10.0-4 and the same winhandler.exe).
 */
public final class WineSession {
    public enum Role {
        /** Not a Wine process. */
        NONE,
        /** Wine's services and desktop: they stay for as long as the session does. */
        SYSTEM,
        WINHANDLER,
        /** A step of Wine's own that ends by itself, or a process that has not become its program yet. */
        BUSY,
        /** Anything else: the game, its launcher, a debugger... An unknown program always counts as one. */
        PROGRAM
    }

    private static final Set<String> SYSTEM = new HashSet<>(Arrays.asList(
        "explorer.exe", "start.exe", "services.exe", "plugplay.exe", "svchost.exe", "rpcss.exe", "winedevice.exe",
        "tabtip.exe", "conhost.exe"));
    private static final Set<String> BUSY = new HashSet<>(Arrays.asList(
        "wineboot.exe", "rundll32.exe", "winemenubuilder.exe", "mscorsvw.exe"));
    private static final Set<String> LOADERS = new HashSet<>(Arrays.asList(
        "wine", "wine64", "wine-preloader", "wine64-preloader", "box64"));

    /** The Wine processes of this app, as one look at /proc found them. */
    public static final class Snapshot {
        public int winhandlerPid = 0;
        public int explorerPid = 0;
        public boolean busy = false;
        public boolean program = false;

        void add(int pid, String arg0, String comm) {
            switch (roleOf(arg0, comm)) {
                case PROGRAM: program = true; break;
                case BUSY: busy = true; break;
                case WINHANDLER: winhandlerPid = pid; break;
                case SYSTEM: if (nameOf(arg0, comm).equals("explorer.exe")) explorerPid = pid; break;
                default:
            }
        }

        /** The session is up and nothing but Wine's own pieces runs in it. */
        public boolean onlyWineLeft() {
            return winhandlerPid != 0 && !program && !busy;
        }
    }

    private WineSession() {}

    public static Role roleOf(String arg0, String comm) {
        String name = nameOf(arg0, comm);
        if (name.isEmpty()) return Role.NONE;
        if (LOADERS.contains(name)) return Role.BUSY;
        // A game may be called start.exe too: Wine's own are in C:\windows or started by their bare name.
        String path = arg0.toLowerCase(Locale.ENGLISH).replace('/', '\\');
        boolean outsideWindows = path.endsWith(".exe") && path.contains("\\") && !path.startsWith("c:\\windows\\");
        if (outsideWindows) return Role.PROGRAM;
        if (name.equals("winhandler.exe")) return Role.WINHANDLER;
        if (SYSTEM.contains(name)) return Role.SYSTEM;
        if (BUSY.contains(name)) return Role.BUSY;
        return Role.PROGRAM;
    }

    /** The program's file name in lower case; a loader's own name while it has not become a program; "" if not Wine. */
    static String nameOf(String arg0, String comm) {
        String name = arg0.substring(Math.max(arg0.lastIndexOf('/'), arg0.lastIndexOf('\\')) + 1).toLowerCase(Locale.ENGLISH);
        if (name.endsWith(".exe")) return name;
        if (LOADERS.contains(name)) {
            // Under Box64 the command line stays the loader's; Wine names the process after its program.
            String program = comm.trim().toLowerCase(Locale.ENGLISH);
            return program.isEmpty() ? name : program;
        }
        // Wine programs without the extension (a .com, a renamed file) still show a Windows path.
        return arg0.matches("(?s)[A-Za-z]:\\\\.*") ? name : "";
    }

    public static Snapshot look() {
        Snapshot snapshot = new Snapshot();
        // Android shows an app only its own processes here.
        String[] entries = new File("/proc").list();
        if (entries == null) return snapshot;
        for (String entry : entries) {
            if (!Character.isDigit(entry.charAt(0))) continue;
            String cmdline = read("/proc/" + entry + "/cmdline");
            int end = cmdline.indexOf('\0');
            String arg0 = end >= 0 ? cmdline.substring(0, end) : cmdline;
            if (arg0.isEmpty()) continue;
            try {
                snapshot.add(Integer.parseInt(entry), arg0, read("/proc/" + entry + "/comm"));
            }
            catch (NumberFormatException e) {}
        }
        return snapshot;
    }

    private static String read(String path) {
        byte[] data = new byte[1024];
        try (FileInputStream in = new FileInputStream(path)) {
            int length = in.read(data);
            return length > 0 ? new String(data, 0, length, StandardCharsets.UTF_8) : "";
        }
        catch (IOException e) {
            return ""; // it ended meanwhile
        }
    }
}
