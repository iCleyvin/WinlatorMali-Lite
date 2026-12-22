package com.winlator.cmod.core;

import android.content.Context;
import android.net.Uri;
import android.util.Log;

import org.apache.commons.compress.archivers.ArchiveInputStream;
import org.apache.commons.compress.archivers.ArchiveOutputStream;
import org.apache.commons.compress.archivers.tar.TarArchiveEntry;
import org.apache.commons.compress.archivers.tar.TarArchiveInputStream;
import org.apache.commons.compress.archivers.tar.TarArchiveOutputStream;
import org.apache.commons.compress.archivers.tar.TarConstants;
import org.apache.commons.compress.compressors.xz.XZCompressorInputStream;
import org.apache.commons.compress.compressors.xz.XZCompressorOutputStream;
import org.apache.commons.compress.compressors.zstandard.ZstdCompressorInputStream;
import org.apache.commons.compress.compressors.zstandard.ZstdCompressorOutputStream;

import java.io.BufferedInputStream;
import java.io.BufferedOutputStream;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileNotFoundException;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;

public abstract class TarCompressorUtils {
    public enum Type {XZ, ZSTD}

    // Winlator Mali Lite: why the last extract() on this thread returned false (which file, which error), so the
    // caller can tell the player instead of only "failed".
    private static final ThreadLocal<String> lastError = new ThreadLocal<>();

    /** The reason the last extract or extractTar/extractZip call on this thread failed, or null. */
    public static String getLastError() {
        return lastError.get();
    }

    private static final String NOT_THIS_FORMAT = "The archive could not be read";
    private static final String DAMAGED = "The archive is damaged";

    /** Whether an extract error means the file is not in the format that was tried: nothing was written yet. */
    public static boolean isNotThisFormat(String error) {
        return error != null && error.startsWith(NOT_THIS_FORMAT);
    }

    /** Whether an extract error means the archive itself is broken (not this format, or damaged part way). */
    public static boolean isBadArchive(String error) {
        return error != null && (error.startsWith(NOT_THIS_FORMAT) || error.startsWith(DAMAGED));
    }

    private static boolean fail(String reason) {
        lastError.set(reason);
        Log.e("TarCompressorUtils", reason);
        return false;
    }

    // Winlator Mali Lite: an archive (a downloaded .wcp, a driver, a backup) only writes inside its destination. A name
    // with "..", or a file written through a link that leads out of the destination, stops the extraction with the
    // entry named, before anything is written there. A name starting with "/" is taken under the destination.
    private static final class Guard {
        private final File destination;
        private String base;
        private final java.util.HashMap<String, Boolean> parents = new java.util.HashMap<>();

        Guard(File destination) {
            this.destination = destination;
        }

        // Why this entry may not be written, or null.
        String check(String entryName, File file) {
            String problem = PathSafety.checkEntryName(entryName);
            if (problem != null) return unsafe(problem);
            File parent = file.getAbsoluteFile().getParentFile();
            if (parent == null) return unsafe("\"" + entryName + "\" has no folder");
            Boolean inside = parents.get(parent.getPath());
            if (inside == null) {
                try {
                    if (base == null) base = destination.getCanonicalPath();
                    String path = parent.getCanonicalPath();
                    inside = path.equals(base) || path.startsWith(base + File.separator);
                } catch (IOException e) {
                    inside = false;
                }
                parents.put(parent.getPath(), inside);
            }
            return inside ? null : unsafe("\"" + entryName + "\" would be written through a link that leads out of " + destination);
        }

        // A link just made can change where later names lead.
        void linkCreated() {
            parents.clear();
        }

        private static String unsafe(String why) {
            return "The archive tries to write outside its folder (" + why + "). It was not extracted: it is damaged or not safe.";
        }
    }

    // Interface to define the exclusion filter
    public interface ExclusionFilter {
        boolean shouldInclude(File file);
    }


    private static void addFile(ArchiveOutputStream tar, File file, String entryName) {
        try {
            tar.putArchiveEntry(tar.createArchiveEntry(file, entryName));
            try (BufferedInputStream inStream = new BufferedInputStream(new FileInputStream(file), StreamUtils.BUFFER_SIZE)) {
                StreamUtils.copy(inStream, tar);
            }
            tar.closeArchiveEntry();
        }
        catch (Exception e) {}
    }

    private static void addLinkFile(ArchiveOutputStream tar, File file, String entryName) {
        try {
            TarArchiveEntry entry = new TarArchiveEntry(entryName, TarConstants.LF_SYMLINK);
            entry.setLinkName(FileUtils.readSymlink(file));
            tar.putArchiveEntry(entry);
            tar.closeArchiveEntry();
        }
        catch (Exception e) {}
    }

    private static void addDirectory(ArchiveOutputStream tar, File folder, String basePath, ExclusionFilter filter) throws IOException {
        File[] files = folder.listFiles();
        if (files == null) return;
        for (File file : files) {
            if (filter != null && !filter.shouldInclude(file)) {
                continue; // Skip files that should be excluded
            }
            if (FileUtils.isSymlink(file)) {
                addLinkFile(tar, file, basePath + file.getName());
            } else if (file.isDirectory()) {
                String entryName = basePath + file.getName() + "/";
                tar.putArchiveEntry(tar.createArchiveEntry(folder, entryName));
                tar.closeArchiveEntry();
                addDirectory(tar, file, entryName, filter);
            } else {
                addFile(tar, file, basePath + file.getName());
            }
        }
    }
    public static void compress(Type type, File file, File destination, int level) {
        compress(type, new File[]{file}, destination, level, null);
    }

    public static void compress(Type type, File file, File destination, int level, ExclusionFilter filter) {
        compress(type, new File[]{file}, destination, level, filter);
    }

    public static void compress(Type type, File[] files, File destination, int level, ExclusionFilter filter) {
        try (OutputStream outStream = getCompressorOutputStream(type, destination, level);
             TarArchiveOutputStream tar = new TarArchiveOutputStream(outStream)) {
            tar.setLongFileMode(TarArchiveOutputStream.LONGFILE_GNU);
            for (File file : files) {
                if (filter != null && !filter.shouldInclude(file)) {
                    continue; // Skip files that should be excluded
                }
                if (FileUtils.isSymlink(file)) {
                    addLinkFile(tar, file, file.getName());
                } else if (file.isDirectory()) {
                    String basePath = file.getName() + "/";
                    tar.putArchiveEntry(tar.createArchiveEntry(file, basePath));
                    tar.closeArchiveEntry();
                    addDirectory(tar, file, basePath, filter);
                } else {
                    addFile(tar, file, file.getName());
                }
            }
            tar.finish();
        } catch (IOException e) {
            e.printStackTrace();
        }
    }


    public static boolean extract(Type type, Context context, String assetFile, File destination) {
        return extract(type, context, assetFile, destination, null);
    }

    public static boolean extract(Type type, Context context, String assetFile, File destination, OnExtractFileListener onExtractFileListener) {
        lastError.remove();
        try {
            return extract(type, context.getAssets().open(assetFile), destination, onExtractFileListener);
        }
        catch (IOException e) {
            return fail("The app has no built-in file " + assetFile + " (" + ErrorReport.describe(e) + ")");
        }
    }

    public static boolean extract(Type type, Context context, Uri source, File destination) {
        return extract(type, context, source, destination, null);
    }

    public static boolean extract(Type type, Context context, Uri source, File destination, OnExtractFileListener onExtractFileListener) {
        lastError.remove();
        if (source == null) return fail("No file was chosen");
        try {
            if (source.toString().startsWith("/")) {
                return extract(type, new FileInputStream(source.toString()), destination, onExtractFileListener);
            } else {
                return extract(type, context.getContentResolver().openInputStream(source), destination, onExtractFileListener);
            }
        }
        catch (FileNotFoundException | SecurityException e) {
            return fail("Could not open " + source + ": " + ErrorReport.describe(e));
        }
    }

    public static boolean extract(Type type, File source, File destination) {
        return extract(type, source, destination, null);
    }

    public static boolean extract(Type type, File source, File destination, OnExtractFileListener onExtractFileListener) {
        lastError.remove();
        if (source == null || !source.isFile()) return fail("File not found: " + source);
        try {
            return extract(type, new BufferedInputStream(new FileInputStream(source), StreamUtils.BUFFER_SIZE), destination, onExtractFileListener);
        }
        catch (FileNotFoundException e) {
            return fail("Could not open " + source + ": " + ErrorReport.describe(e));
        }
    }

    private static boolean extract(Type type, InputStream source, File destination, OnExtractFileListener onExtractFileListener) {
        if (source == null) return fail("Could not open the file to extract");
        File current = null;
        // Set while a file is being written, so a failure says whether the phone (full, read-only) or the archive
        // (cut short, damaged) broke.
        boolean writing = false;
        try (InputStream inStream = getCompressorInputStream(type, source);
             ArchiveInputStream tar = new TarArchiveInputStream(inStream)) {
            TarArchiveEntry entry;
            Guard guard = new Guard(destination);
            while ((entry = (TarArchiveEntry)tar.getNextEntry()) != null) {
                if (!tar.canReadEntryData(entry)) continue;
                File file = new File(destination, entry.getName());
                String unsafe = guard.check(entry.getName(), file);
                if (unsafe != null) return fail(unsafe);

                if (onExtractFileListener != null) {
                    file = onExtractFileListener.onExtractFile(file, entry.getSize());
                    if (file == null) continue;
                }
                current = file;

                if (entry.isDirectory()) {
                    if (!file.isDirectory()) file.mkdirs();
                }
                else {
                    // Archives made without folder entries (tar of a file list) are fine too: the guard has already
                    // checked that this path stays inside the destination.
                    File parent = file.getParentFile();
                    if (parent != null && !parent.isDirectory()) parent.mkdirs();
                    if (entry.isSymbolicLink()) {
                        FileUtils.symlink(entry.getLinkName(), file.getAbsolutePath());
                        guard.linkCreated();
                    }
                    else {
                        // A link left here (by this archive or before) is replaced, never written through.
                        if (FileUtils.isSymlink(file)) file.delete();
                        writing = true;
                        try (BufferedOutputStream outStream = new BufferedOutputStream(new FileOutputStream(file), StreamUtils.BUFFER_SIZE)) {
                            byte[] buffer = new byte[StreamUtils.BUFFER_SIZE];
                            while (true) {
                                writing = false;
                                int read = tar.read(buffer);
                                writing = true;
                                if (read == -1) break;
                                outStream.write(buffer, 0, read);
                            }
                        }
                        writing = false;
                    }
                }

                FileUtils.chmod(file, 0771);
            }
            return true;
        }
        catch (IOException | RuntimeException e) {
            if (current == null)
                return fail(NOT_THIS_FORMAT + " (damaged or not a ." + (type == Type.XZ ? "tar.xz" : "tzst") + " file): " + ErrorReport.describe(e));
            return fail(writing ? "Failed while writing " + current + ": " + ErrorReport.describe(e)
                                : DAMAGED + ": it broke off while unpacking " + current.getName() + " (" + ErrorReport.describe(e) + ")");
        }
    }

    private static InputStream getCompressorInputStream(Type type, InputStream source) throws IOException {
        if (type == Type.XZ) {
            return new XZCompressorInputStream(source);
        }
        else if (type == Type.ZSTD) {
            return new ZstdCompressorInputStream(source);
        }
        return null;
    }

    private static OutputStream getCompressorOutputStream(Type type, File destination, int level) throws IOException {
        if (type == Type.XZ) {
            return new XZCompressorOutputStream(new BufferedOutputStream(new FileOutputStream(destination), StreamUtils.BUFFER_SIZE), level);
        }
        else if (type == Type.ZSTD) {
            return new ZstdCompressorOutputStream(new BufferedOutputStream(new FileOutputStream(destination), StreamUtils.BUFFER_SIZE), level);
        }
        return null;
    }

    public static void archive(File[] files, File destination, ExclusionFilter filter) {
        try (OutputStream outStream = new BufferedOutputStream(new FileOutputStream(destination), StreamUtils.BUFFER_SIZE);
             TarArchiveOutputStream tar = new TarArchiveOutputStream(outStream)) {
            tar.setLongFileMode(TarArchiveOutputStream.LONGFILE_GNU);
            for (File file : files) {
                if (filter != null && !filter.shouldInclude(file)) {
                    continue; // Skip files that should be excluded
                }
                if (FileUtils.isSymlink(file)) {
                    addLinkFile(tar, file, file.getName());
                } else if (file.isDirectory()) {
                    String basePath = file.getName() + "/";
                    tar.putArchiveEntry(tar.createArchiveEntry(file, basePath));
                    tar.closeArchiveEntry();
                    addDirectory(tar, file, basePath, filter);
                } else {
                    addFile(tar, file, file.getName());
                }
            }
            tar.finish();
        } catch (IOException e) {
            e.printStackTrace();
        }
    }

    public static boolean extractTar(File source, File destination, OnExtractFileListener onExtractFileListener) {
        lastError.remove();
        if (source == null || !source.isFile()) return fail("File not found: " + source);
        try (InputStream inStream = new BufferedInputStream(new FileInputStream(source), StreamUtils.BUFFER_SIZE);
             TarArchiveInputStream tar = new TarArchiveInputStream(inStream)) {
            TarArchiveEntry entry;
            String topLevelDirectory = null;
            Guard guard = new Guard(destination);
            while ((entry = (TarArchiveEntry) tar.getNextEntry()) != null) {
                if (!tar.canReadEntryData(entry)) continue;

                // Get the top-level directory name
                String entryName = entry.getName();
                if (topLevelDirectory == null) {
                    if (entry.isDirectory()) {
                        topLevelDirectory = entryName;
                        continue; // Skip creating the top-level directory
                    }
                }

                // Skip the entire tmp directory
                if (entryName.contains("/tmp/")) {
                    Log.d("RestoreOp", "Skipping tmp directory: " + entryName);
                    continue;
                }

                // Adjust the extraction path to remove the top-level directory
                String adjustedName = entryName;
                if (topLevelDirectory != null && entryName.startsWith(topLevelDirectory)) {
                    adjustedName = entryName.substring(topLevelDirectory.length()).replaceFirst("^/+", "");
                    if (adjustedName.isEmpty()) continue;
                }
                File file = new File(destination, adjustedName);
                String unsafe = guard.check(adjustedName, file);
                if (unsafe != null) return fail(unsafe);

                if (onExtractFileListener != null) {
                    file = onExtractFileListener.onExtractFile(file, entry.getSize());
                    if (file == null) continue;
                }

                if (entry.isDirectory()) {
                    if (!file.isDirectory()) file.mkdirs();
                } else {
                    File parent = file.getParentFile();
                    if (parent != null && !parent.isDirectory()) parent.mkdirs();
                    if (entry.isSymbolicLink()) {
                        FileUtils.symlink(entry.getLinkName(), file.getAbsolutePath());
                        guard.linkCreated();
                    } else {
                        if (FileUtils.isSymlink(file)) file.delete();
                        try (BufferedOutputStream outStream = new BufferedOutputStream(new FileOutputStream(file), StreamUtils.BUFFER_SIZE)) {
                            StreamUtils.copyOrThrow(tar, outStream);
                        }
                    }
                }

                FileUtils.chmod(file, 0771);
            }
            return true;
        } catch (IOException | RuntimeException e) {
            Log.e("RestoreOp", "Failed to extract tar file", e);
            return fail("Could not extract " + source + ": " + ErrorReport.describe(e));
        }
    }

    public static boolean extractZip(File source, File destination) {
        lastError.remove();
        if (source == null || !source.isFile()) return fail("File not found: " + source);
        try (java.util.zip.ZipInputStream zis = new java.util.zip.ZipInputStream(new BufferedInputStream(new FileInputStream(source)))) {
            java.util.zip.ZipEntry entry;
            Guard guard = new Guard(destination);
            while ((entry = zis.getNextEntry()) != null) {
                File file = new File(destination, entry.getName());
                String unsafe = guard.check(entry.getName(), file);
                if (unsafe != null) return fail(unsafe);
                if (entry.isDirectory()) {
                    if (!file.isDirectory()) file.mkdirs();
                } else {
                    File parent = file.getParentFile();
                    if (parent != null && !parent.exists()) parent.mkdirs();
                    if (FileUtils.isSymlink(file)) file.delete();
                    try (BufferedOutputStream bos = new BufferedOutputStream(new FileOutputStream(file))) {
                        byte[] buffer = new byte[StreamUtils.BUFFER_SIZE];
                        int len;
                        while ((len = zis.read(buffer)) > 0) bos.write(buffer, 0, len);
                    }
                }
                zis.closeEntry();
                FileUtils.chmod(file, 0771);
            }
            return true;
        } catch (IOException | RuntimeException e) {
            return fail("Could not extract " + source + ": " + ErrorReport.describe(e));
        }
    }

    public static String readTextFile(Type type, Context context, String assetFile, String fileName) {
        try {
            return readTextFile(type, context.getAssets().open(assetFile), fileName);
        } catch (IOException e) {
            return null;
        }
    }

    public static String readTextFile(Type type, File source, String fileName) {
        if (source == null || !source.isFile()) return null;
        try {
            return readTextFile(type, new BufferedInputStream(new FileInputStream(source), StreamUtils.BUFFER_SIZE), fileName);
        } catch (FileNotFoundException e) {
            return null;
        }
    }

    public static String readTextFile(Type type, InputStream source, String fileName) {
        if (source == null) return null;
        try (InputStream inStream = getCompressorInputStream(type, source);
             TarArchiveInputStream tar = new TarArchiveInputStream(inStream)) {
            TarArchiveEntry entry;
            while ((entry = (TarArchiveEntry) tar.getNextEntry()) != null) {
                if (entry.getName().equals(fileName)) {
                    ByteArrayOutputStream outStream = new ByteArrayOutputStream();
                    StreamUtils.copy(tar, outStream);
                    return outStream.toString();
                }
            }
        } catch (IOException e) {
            e.printStackTrace();
        }
        return null;
    }


}







