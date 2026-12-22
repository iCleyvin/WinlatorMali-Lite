package com.winlator.cmod.core;

import java.io.File;
import java.io.IOException;

/**
 * Winlator Mali Lite: names that come from outside (a catalog, a downloaded package's profile.json, an archive's
 * entries) only ever land where they are meant to. "../x", "a/../../b", "/data/...", "" or a control character could
 * otherwise write, or delete, anywhere in the app's files.
 */
public final class PathSafety {
    private PathSafety() {}

    /** Why a name cannot be one folder or file name ("" rejected, no "/", "\", "." or ".."), or null when it can. */
    public static String checkName(String name) {
        if (name == null || name.trim().isEmpty()) return "the name is empty";
        if (name.equals(".") || name.equals("..")) return "\"" + name + "\" is not a name";
        if (name.indexOf('/') >= 0 || name.indexOf('\\') >= 0) return "\"" + printable(name) + "\" contains a / or \\";
        for (int i = 0; i < name.length(); i++) {
            char c = name.charAt(i);
            if (c < 0x20 || c == 0x7f) return "\"" + printable(name) + "\" contains a control character";
        }
        return null;
    }

    /** The file "name" inside "parent"; throws with the reason when the name is not one plain name or lands elsewhere. */
    public static File child(File parent, String name) throws IOException {
        String problem = checkName(name);
        if (problem != null) throw new IOException("Not a valid name: " + problem);
        File file = new File(parent, name);
        if (!isInside(parent, file)) throw new IOException("Not a valid name: \"" + printable(name) + "\" would land outside " + parent);
        return file;
    }

    /** Whether "file", links resolved, is inside "dir" (and is not "dir" itself). */
    public static boolean isInside(File dir, File file) {
        try {
            String base = dir.getCanonicalPath();
            String path = file.getCanonicalPath();
            return path.startsWith(base.endsWith(File.separator) ? base : base + File.separator);
        } catch (IOException e) {
            return false;
        }
    }

    /**
     * Why an archive entry's name cannot be extracted under its destination (a ".." step, a drive), or null. As tar
     * without -P does, a name starting with "/" ("/usr/lib/x") is taken under the destination (new File(dest, name)
     * does just that). Only the name is checked here; links already on disk are checked with isInside when the entry
     * is written.
     */
    public static String checkEntryName(String entryName) {
        if (entryName == null || entryName.isEmpty()) return "an entry has no name";
        String name = entryName.replace('\\', '/');
        while (name.startsWith("/")) name = name.substring(1);
        if (name.length() > 1 && name.charAt(1) == ':') return "\"" + printable(entryName) + "\" is a drive path";
        for (String step : name.split("/"))
            if (step.equals("..")) return "\"" + printable(entryName) + "\" climbs out of the folder with \"..\"";
        for (int i = 0; i < name.length(); i++)
            if (name.charAt(i) < 0x20) return "\"" + printable(entryName) + "\" contains a control character";
        return null;
    }

    private static String printable(String text) {
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < text.length() && i < 120; i++) {
            char c = text.charAt(i);
            sb.append(c < 0x20 || c == 0x7f ? '?' : c);
        }
        return sb.toString();
    }
}
