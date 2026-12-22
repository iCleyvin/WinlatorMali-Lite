package com.winlator.cmod.core;

import android.content.Context;
import android.content.res.AssetManager;
import android.database.Cursor;
import android.graphics.Bitmap;
import android.net.Uri;
import android.os.Environment;
import android.os.StatFs;
import android.provider.DocumentsContract;
import android.provider.OpenableColumns;
import android.system.ErrnoException;
import android.system.Os;
import android.util.Log;

import java.io.BufferedInputStream;
import java.io.BufferedOutputStream;
import java.io.BufferedReader;
import java.io.BufferedWriter;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.FileWriter;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.io.RandomAccessFile;
import java.io.UnsupportedEncodingException;
import java.net.URLDecoder;
import java.nio.channels.FileChannel;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.Stack;
import java.util.UUID;
import java.util.concurrent.Executors;



public abstract class FileUtils {

    private static final String TAG = "FileUtils";

    public static long getDirectorySize(File dir) {
        if (dir == null || !dir.exists()) return 0L;
        if (dir.isFile()) return dir.length();
        long size = 0;
        File[] files = dir.listFiles();
        if (files != null) {
            for (File f : files) {
                // A link is not followed: a Wine prefix links z: to "/", which would count the whole phone (and loop).
                if (isSymlink(f)) continue;
                if (f.isFile()) size += f.length();
                else if (f.isDirectory()) size += getDirectorySize(f);
            }
        }
        return size;
    }

    public static byte[] read(Context context, String assetFile) {
        try (InputStream inStream = context.getAssets().open(assetFile)) {
            return StreamUtils.copyToByteArray(inStream);
        }
        catch (IOException e) {
            return null;
        }
    }

    public static byte[] read(File file) {
        try (InputStream inStream = new BufferedInputStream(new FileInputStream(file))) {
            return StreamUtils.copyToByteArray(inStream);
        }
        catch (IOException e) {
            return null;
        }
    }

    public static String readString(Context context, String assetFile) {
        return new String(read(context, assetFile), StandardCharsets.UTF_8);
    }

    public static String readString(File file) {
        return new String(read(file), StandardCharsets.UTF_8);
    }

    public static String readString(Context context, Uri uri) {
        StringBuilder sb = new StringBuilder();
        try (InputStream inputStream = context.getContentResolver().openInputStream(uri);
             BufferedReader reader = new BufferedReader(new InputStreamReader(inputStream))) {
            String line;
            while ((line = reader.readLine()) != null) sb.append(line);
            return sb.toString();
        }
        catch (IOException e) {
            return null;
        }
    }

    public static boolean write(File file, byte[] data) {
        try (OutputStream os = new FileOutputStream(file)) {
            os.write(data, 0, data.length);
            return true;
        }
        catch (IOException e) {
            e.printStackTrace();
        }
        return false;
    }

    /**
     * Winlator Mali Lite: writes through a temporary file next to it and a rename, so a full phone or a crash leaves either the old
     * file or the new one, never half of one. Returns why it failed (no space, no permission...), or null.
     */
    public static String writeStringAtomically(File file, String data) {
        File tmp = null;
        try {
            // A new file of its own: never one, or a link, that was already there under that name.
            tmp = File.createTempFile(file.getName() + ".", ".tmp", file.getAbsoluteFile().getParentFile());
            try (FileOutputStream out = new FileOutputStream(tmp)) {
                out.write(data.getBytes(java.nio.charset.StandardCharsets.UTF_8));
                out.getFD().sync();
            }
        }
        catch (IOException e) {
            if (tmp != null) tmp.delete();
            return describeWriteFailure(file, e);
        }
        if (!tmp.renameTo(file)) {
            tmp.delete();
            return "Could not replace " + file + " with its new version.";
        }
        return null;
    }

    /** A write error in words: no space (with what is free), no permission, read-only storage, or the error itself. */
    public static String describeWriteFailure(File file, IOException e) {
        String message = String.valueOf(e.getMessage());
        File dir = file.getAbsoluteFile().getParentFile();
        if (message.contains("ENOSPC") || message.contains("No space left"))
            return "No space left on the phone to write " + file + " (" + StringUtils.formatBytes(dir != null ? dir.getUsableSpace() : 0) + " free). Free some space and try again.";
        if (message.contains("EACCES") || message.contains("Permission denied"))
            return "No permission to write " + file + ".";
        if (message.contains("EROFS") || message.contains("Read-only"))
            return "The storage is read-only: " + file + " could not be written.";
        if (message.contains("ENOENT") || message.contains("No such file"))
            return "The folder of " + file + " is missing, so it could not be written.";
        return "Could not write " + file + ": " + ErrorReport.describe(e);
    }

    public static boolean writeString(File file, String data) {
        try (BufferedWriter bw = new BufferedWriter(new FileWriter(file))) {
            bw.write(data);
            bw.flush();
            return true;
        }
        catch (IOException e) {
            e.printStackTrace();
        }
        return false;
    }

    public static void symlink(File linkTarget, File linkFile) {
        symlink(linkTarget.getAbsolutePath(), linkFile.getAbsolutePath());
    }

    public static void symlink(String linkTarget, String linkFile) {
        try {
            (new File(linkFile)).delete();
            Os.symlink(linkTarget, linkFile);
        }
        catch (ErrnoException e) {}
    }

    public static boolean isSymlink(File file) {
        return Files.isSymbolicLink(file.toPath());
    }

    public static boolean delete(File targetFile) {
        if (targetFile == null) return false;
        if (targetFile.isDirectory()) {
            if (!isSymlink(targetFile)) if (!clear(targetFile)) return false;
        }
        return targetFile.delete();
    }

    public static boolean clear(File targetFile) {
        if (targetFile == null) return false;
        if (targetFile.isDirectory()) {
            File[] files = targetFile.listFiles();
            if (files != null) {
                for (File file : files) {
                    if (!delete(file)) return false;
                }
            }
        }
        return true;
    }

    public static boolean isEmpty(File targetFile) {
        if (targetFile == null) return true;
        if (targetFile.isDirectory()) {
            String[] files = targetFile.list();
            return files == null || files.length == 0;
        }
        else return targetFile.length() == 0;
    }

    public static boolean copy(File srcFile, File dstFile) {
        return copy(srcFile, dstFile, null);
    }

    // Links in the source are skipped; a link at a target is replaced, never written through. A folder copy goes on
    // past a file that fails and returns false at the end, so callers can tell (it used to report success).
    public static boolean copy(File srcFile, File dstFile, Callback<File> callback) {
        return copyOrWhy(srcFile, dstFile, callback) == null;
    }

    /**
     * As copy, but says what went wrong: the first file that could not be copied and why ("path: reason"), or null
     * when everything was. A folder copy still goes on past a failed file, so as much as possible is copied.
     */
    public static String copyOrWhy(File srcFile, File dstFile, Callback<File> callback) {
        return copyOrWhy(srcFile, dstFile, callback, null);
    }

    /** As copyOrWhy, leaving out (with all they hold) the files and folders {@code leaveOut} accepts. */
    public static String copyOrWhy(File srcFile, File dstFile, Callback<File> callback, java.io.FileFilter leaveOut) {
        String[] firstError = {null};
        copyInto(srcFile, dstFile, callback, leaveOut, firstError);
        return firstError[0];
    }

    private static void copyInto(File srcFile, File dstFile, Callback<File> callback, java.io.FileFilter leaveOut, String[] firstError) {
        if (isSymlink(srcFile)) return;
        if (leaveOut != null && leaveOut.accept(srcFile)) {
            Log.i(TAG, srcFile + ": left out of the copy");
            return;
        }
        if (srcFile.isDirectory()) {
            if (isSymlink(dstFile)) dstFile.delete();
            if (!dstFile.isDirectory() && !dstFile.mkdirs()) {
                noteError(firstError, dstFile + ": the folder could not be created");
                return;
            }
            if (callback != null) callback.call(dstFile);

            String[] filenames = srcFile.list();
            if (filenames == null) {
                noteError(firstError, srcFile + ": its contents could not be read");
                return;
            }
            for (String filename : filenames) copyInto(new File(srcFile, filename), new File(dstFile, filename), callback, leaveOut, firstError);
            return;
        }
        File parent = dstFile.getParentFile();
        if (!srcFile.exists()) {
            noteError(firstError, srcFile + ": not found");
            return;
        }
        // A socket, a FIFO or a device is not data to copy (a session's wineserver socket, left when Android killed the
        // app, aborted a duplicate; opening a FIFO would wait forever): left out, not a failure.
        if (!srcFile.isFile()) {
            Log.i(TAG, srcFile + ": not a regular file, left out of the copy");
            return;
        }
        if (parent != null && !parent.exists() && !parent.mkdirs()) {
            noteError(firstError, parent + ": the folder could not be created");
            return;
        }
        if (isSymlink(dstFile)) dstFile.delete();

        try (FileChannel inChannel = (new FileInputStream(srcFile)).getChannel();
             FileChannel outChannel = (new FileOutputStream(dstFile)).getChannel()) {
            long size = inChannel.size();
            for (long done = 0; done < size; ) {
                long n = inChannel.transferTo(done, size - done, outChannel);
                if (n <= 0) throw new IOException("the copy stopped at " + done + " of " + size + " bytes");
                done += n;
            }
            if (callback != null) callback.call(dstFile);
        } catch (IOException e) {
            Log.e(TAG, "Failed to copy file: " + srcFile.getAbsolutePath() + " to " + dstFile.getAbsolutePath(), e);
            noteError(firstError, describeWriteFailure(dstFile, e));
        }
    }

    private static void noteError(String[] firstError, String error) {
        Log.e(TAG, error);
        if (firstError[0] == null) firstError[0] = error;
    }

    /**
     * Deletes a file or folder (links are removed, never followed) and says what could not be deleted and why
     * ("path: reason"), or null when everything went.
     */
    public static String deleteOrWhy(File target) {
        if (target == null) return "nothing to delete";
        java.nio.file.Path path = target.toPath();
        if (!java.nio.file.Files.exists(path, java.nio.file.LinkOption.NOFOLLOW_LINKS)) return null;
        if (!isSymlink(target) && target.isDirectory()) {
            File[] children = target.listFiles();
            if (children == null) return target + ": its contents could not be read";
            for (File child : children) {
                String problem = deleteOrWhy(child);
                if (problem != null) return problem;
            }
        }
        try {
            java.nio.file.Files.delete(path);
            return null;
        } catch (java.nio.file.FileSystemException e) {
            // Its message repeats the path: only the reason ("Operation not permitted") is added.
            return target + ": " + (e.getReason() != null ? e.getReason() : e.getClass().getSimpleName());
        } catch (IOException e) {
            return target + ": " + ErrorReport.describe(e);
        }
    }

    /**
     * Winlator Mali Lite: copies a file or folder that came from a package (a .wcp, a download) to dst, which must end
     * up inside dstRoot. A link in the source, at any depth, is copied as the file or folder it leads to when that is
     * inside srcRoot (the package); one that leads out of it, or to nothing, is not copied and is reported. No link
     * is copied as a link. Every link gets its copy at its own place (x32 -> x86 and lib32 -> x86 both); only a link
     * back into a folder being copied (a loop) adds nothing that is not already there, so it is skipped (logged, not
     * a failure). A package that multiplies itself through links stops at maxUntrustedEntries or maxUntrustedBytes,
     * with that said. A link at a target file is
     * replaced, not written through; and every target is checked, links resolved, to be inside dstRoot before anything
     * is written (a folder link that stays inside, such as home/xuser, is kept). The source itself, every folder on its
     * path resolved, must be inside srcRoot: a link in a middle folder of the path is not followed out either. Returns
     * what could not be copied ("path: why"); empty when everything was.
     */
    public static java.util.List<String> copyUntrusted(File src, File srcRoot, File dst, File dstRoot) {
        UntrustedCopy copy = new UntrustedCopy(srcRoot, dstRoot);
        String name = src.getName();
        if (!PathSafety.isInside(srcRoot, src)) {
            copy.failed.add(name + ": " + src + " leads out of " + srcRoot + ", refused");
            return copy.failed;
        }
        copy.copy(src, dst, name);
        return copy.failed;
    }

    // Far above anything copied this way (a component's folders hold tens of files and tens of MB); a package made to
    // multiply itself through links stops here, said, before it fills the phone. Not final so the tests can lower them.
    static long maxUntrustedEntries = 50_000;
    static long maxUntrustedBytes = 1L << 30;

    private static final class UntrustedCopy {
        final File srcRoot, dstRoot;
        final java.util.List<String> failed = new java.util.ArrayList<>();
        // The folders being copied on the way here: a link back into one is a loop.
        final java.util.Set<String> open = new java.util.HashSet<>();
        long entries, bytes;
        boolean stopped;

        UntrustedCopy(File srcRoot, File dstRoot) {
            this.srcRoot = srcRoot;
            this.dstRoot = dstRoot;
        }

        void copy(File src, File dst, String name) {
            if (stopped) return;
            // The package's own link to one of its own files or folders is copied as that file or folder.
            if (isSymlink(src)) {
                File target = null;
                try {
                    if (PathSafety.isInside(srcRoot, src)) target = src.getCanonicalFile();
                } catch (IOException e) {
                    // Not resolved: refused just below.
                }
                if (target == null || !target.exists()) {
                    failed.add(name + ": is a link that leads " + (target == null ? "out of the package" : "to nothing") + ", not copied");
                    return;
                }
                src = target;
            }
            boolean folder = src.isDirectory();
            if (!folder && !src.isFile()) {
                failed.add(name + ": not a regular file" + (src.exists() ? "" : " (missing)"));
                return;
            }
            if (++entries > maxUntrustedEntries) {
                stop(name, "more than " + maxUntrustedEntries + " files and folders");
                return;
            }
            // Checked before anything is created: mkdirs through a link would already have written outside.
            if (!PathSafety.isInside(dstRoot, new File(folder ? dst : dst.getAbsoluteFile().getParentFile(), "x"))) {
                failed.add(name + ": its target " + dst + " leads out of " + dstRoot + ", not copied");
                return;
            }
            if (folder) copyFolder(src, dst, name);
            else copyFile(src, dst, name);
        }

        private void copyFolder(File src, File dst, String name) {
            String key;
            try {
                key = src.getCanonicalPath();
            } catch (IOException e) {
                key = src.getAbsolutePath();
            }
            if (open.contains(key)) {
                Log.d("FileUtils", name + " leads back into " + key + ", which is being copied: skipped");
                return;
            }
            if (!dst.isDirectory() && !dst.mkdirs()) {
                failed.add(name + ": could not create " + dst);
                return;
            }
            String[] names = src.list();
            if (names == null) {
                failed.add(name + ": could not be read");
                return;
            }
            open.add(key);
            try {
                for (String child : names) copy(new File(src, child), new File(dst, child), name + "/" + child);
            } finally {
                open.remove(key);
            }
        }

        private void copyFile(File src, File dst, String name) {
            bytes += src.length();
            if (bytes > maxUntrustedBytes) {
                stop(name, "more than " + StringUtils.formatBytes(maxUntrustedBytes));
                return;
            }
            File parent = dst.getAbsoluteFile().getParentFile();
            if (parent != null && !parent.isDirectory() && !parent.mkdirs()) {
                failed.add(name + ": could not create " + parent);
                return;
            }
            if (isSymlink(dst)) dst.delete();
            else if (dst.isDirectory()) {
                failed.add(name + ": a folder is in the way at " + dst);
                return;
            }
            try (FileInputStream in = new FileInputStream(src); FileOutputStream out = new FileOutputStream(dst)) {
                FileChannel inChannel = in.getChannel(), outChannel = out.getChannel();
                long size = inChannel.size();
                for (long done = 0; done < size; ) {
                    long n = inChannel.transferTo(done, size - done, outChannel);
                    if (n <= 0) throw new IOException("the copy stopped at " + done + " of " + size + " bytes");
                    done += n;
                }
            } catch (IOException e) {
                failed.add(name + ": " + describeWriteFailure(dst, e));
            }
        }

        private void stop(String name, String what) {
            stopped = true;
            failed.add(name + ": the package copies " + what + " (through its links), far more than any real one: the copy was stopped there");
        }
    }



    public static boolean copy(Context context, Object src, File dstFile, Callback<File> callback) {
        if (src instanceof File) {
            // Handle File to File copying
            File sourceFile = (File) src;
            if (isSymlink(sourceFile)) return true;
            if (sourceFile.isDirectory()) {
                if (!dstFile.exists() && !dstFile.mkdirs()) return false;
                if (callback != null) callback.call(dstFile);

                String[] filenames = sourceFile.list();
                if (filenames != null) {
                    for (String filename : filenames) {
                        if (!copy(context, new File(sourceFile, filename), new File(dstFile, filename), callback)) {
                            return false;
                        }
                    }
                }
            } else {
                File parent = dstFile.getParentFile();
                if (!sourceFile.exists() || (parent != null && !parent.exists() && !parent.mkdirs())) return false;

                try (FileChannel inChannel = (new FileInputStream(sourceFile)).getChannel();
                     FileChannel outChannel = (new FileOutputStream(dstFile)).getChannel()) {
                    inChannel.transferTo(0, inChannel.size(), outChannel);

                    if (callback != null) callback.call(dstFile);
                    return dstFile.exists();
                } catch (IOException e) {
                    e.printStackTrace();
                    return false;
                }
            }
        } else if (src instanceof Uri) {
            // Handle Uri to File copying, which requires a Context
            if (context == null) {
                throw new IllegalArgumentException("Context is required for Uri to File copying");
            }
            Uri srcUri = (Uri) src;
            try (InputStream inputStream = context.getContentResolver().openInputStream(srcUri);
                 OutputStream outputStream = new FileOutputStream(dstFile)) {
                byte[] buffer = new byte[1024];
                int length;

                while ((length = inputStream.read(buffer)) > 0) {
                    outputStream.write(buffer, 0, length);
                }

                if (callback != null) callback.call(dstFile);
                return true;
            } catch (Exception e) {
                e.printStackTrace();
                return false;
            }
        }

        // Return false if src is neither File nor Uri
        return false;
    }




    public static void copy(Context context, String assetFile, File dstFile) {
        if (isDirectory(context, assetFile)) {
            if (!dstFile.isDirectory()) dstFile.mkdirs();
            try {
                String[] filenames = context.getAssets().list(assetFile);
                for (String filename : filenames) {
                    String relativePath = StringUtils.addEndSlash(assetFile)+filename;
                    if (isDirectory(context, relativePath)) {
                        copy(context, relativePath, new File(dstFile, filename));
                    }
                    else copy(context, relativePath, dstFile);
                }
            }
            catch (IOException e) {}
        }
        else {
            if (dstFile.isDirectory()) dstFile = new File(dstFile, FileUtils.getName(assetFile));
            File parent = dstFile.getParentFile();
            if (!parent.isDirectory()) parent.mkdirs();
            try (InputStream inStream = context.getAssets().open(assetFile);
                 BufferedOutputStream outStream = new BufferedOutputStream(new FileOutputStream(dstFile), StreamUtils.BUFFER_SIZE)) {
                StreamUtils.copy(inStream, outStream);
            }
            catch (IOException e) {}
        }
    }

    public static boolean copy(Context context, Uri uri, File dest) {
        try (InputStream inputStream = context.getContentResolver().openInputStream(uri);
             OutputStream outputStream = new FileOutputStream(dest)) {
            byte[] buffer = new byte[1024];
            int length;

            while ((length = inputStream.read(buffer)) > 0)
                outputStream.write(buffer, 0, length);
        } catch (Exception e) {
            e.printStackTrace();
            return false;
        }
        return true;
    }

    public static ArrayList<String> readLines(File file) {
        ArrayList<String> lines = new ArrayList<>();
        try (FileInputStream fis = new FileInputStream(file)) {
            BufferedReader reader = new BufferedReader(new InputStreamReader(fis));
            String line;
            while ((line = reader.readLine()) != null) lines.add(line);
        }
        catch (IOException e) {
            e.printStackTrace();
        }
        return lines;
    }

    public static String getName(String path) {
        if (path == null) return "";
        path = StringUtils.removeEndSlash(path);
        int index = Math.max(path.lastIndexOf('/'), path.lastIndexOf('\\'));
        return path.substring(index + 1);
    }

    public static String getBasename(String path) {
        return getName(path).replaceFirst("\\.[^\\.]+$", "");
    }

    public static String getDirname(String path) {
        if (path == null) return "";
        path = StringUtils.removeEndSlash(path);
        int index = Math.max(path.lastIndexOf('/'), path.lastIndexOf('\\'));
        return path.substring(0, index);
    }

    public static void chmod(File file, int mode) {
        try {
            Os.chmod(file.getAbsolutePath(), mode);
        }
        catch (ErrnoException e) {}
    }

    public static File createTempFile(File parent, String prefix) {
        File tempFile = null;
        boolean exists = true;
        while (exists) {
            tempFile = new File(parent, prefix+"-"+ UUID.randomUUID().toString().replace("-", "")+".tmp");
            exists = tempFile.exists();
        }
        return tempFile;
    }

    public static String getFilePathFromUriUsingSAF(Context context, Uri uri) {
        Log.d(TAG, "getFilePathFromUriUsingSAF called with URI: " + uri.toString());

        String documentId;
        try {
            documentId = DocumentsContract.getTreeDocumentId(uri);
        } catch (IllegalArgumentException e) {
            Log.e(TAG, "Invalid URI: " + uri.toString(), e);
            return null;
        }

        Log.d(TAG, "Document ID: " + documentId);
        String[] split = documentId.split(":");
        String type = split[0];
        String path = split.length > 1 ? split[1] : "";

        try {
            path = URLDecoder.decode(path, "UTF-8");
        } catch (UnsupportedEncodingException e) {
            Log.e(TAG, "Error decoding path: " + path, e);
            return null;
        }

        if ("primary".equalsIgnoreCase(type)) {
            return Environment.getExternalStorageDirectory() + "/" + path;
        } else {
            return "/mnt/media_rw/" + type + "/" + path;
        }
    }


    public static String getFilePathFromUri(Context context, Uri uri) {
        Log.d(TAG, "getFilePathFromUri called with URI: " + uri.toString());
        String filePath = getFilePathFromUriUsingSAF(context, uri);
        Log.d(TAG, "File path obtained: " + filePath);
        return filePath;
    }


    public static boolean contentEquals(File origin, File target) {
        if (origin.length() != target.length()) return false;

        try (InputStream inStream1 = new BufferedInputStream(new FileInputStream(origin));
             InputStream inStream2 = new BufferedInputStream(new FileInputStream(target))) {
            int data;
            while ((data = inStream1.read()) != -1) {
                if (data != inStream2.read()) return false;
            }
            return true;
        }
        catch (IOException e) {
            return false;
        }
    }

    public static void getSizeAsync(File file, Callback<Long> callback) {
        Executors.newSingleThreadExecutor().execute(() -> getSize(file, callback));
    }

    private static void getSize(File file, Callback<Long> callback) {
        if (file == null) return;
        if (file.isFile()) {
            callback.call(file.length());
            return;
        }

        Stack<File> stack = new Stack<>();
        stack.push(file);

        while (!stack.isEmpty()) {
            File current = stack.pop();
            File[] files = current.listFiles();
            if (files == null) continue;
            for (File f : files) {
                if (f.isDirectory()) {
                    stack.push(f);
                }
                else {
                    long length = f.length();
                    if (length > 0) callback.call(length);
                }
            }
        }
    }

    public static long getSize(Context context, String assetFile) {
        try (InputStream inStream = context.getAssets().open(assetFile)) {
            return inStream.available();
        }
        catch (IOException e) {
            return 0;
        }
    }

    public static long getInternalStorageSize() {
        File dataDir = Environment.getDataDirectory();
        StatFs stat = new StatFs(dataDir.getPath());
        long blockSize = stat.getBlockSizeLong();
        long totalBlocks = stat.getBlockCountLong();
        return totalBlocks * blockSize;
    }

    public static boolean isDirectory(Context context, String assetFile) {
        try {
            String[] files = context.getAssets().list(assetFile);
            return files != null && files.length > 0;
        }
        catch (IOException e) {
            return false;
        }
    }

    public static String toRelativePath(String basePath, String fullPath) {
        return StringUtils.removeEndSlash((fullPath.startsWith("/") ? "/" : "")+(new File(basePath).toURI().relativize(new File(fullPath).toURI()).getPath()));
    }

    public static int readInt(String path) {
        int result = 0;
        try {
            try (RandomAccessFile reader = new RandomAccessFile(path, "r")) {
                String line = reader.readLine();
                result = !line.isEmpty() ? Integer.parseInt(line) : 0;
            }
        }
        catch (Exception e) {}
        return result;
    }

    public static String readSymlink(File file) {
        try {
            return Files.readSymbolicLink(file.toPath()).toString();
        }
        catch (IOException e) {
            return "";
        }
    }

    public static String readAssetsFile(Context context, String fileName) {
        try {
            String l;
            AssetManager assetManager = context.getAssets();
            InputStream is = assetManager.open(fileName);

            BufferedReader reader = new BufferedReader(new InputStreamReader(is));
            StringBuilder sb = new StringBuilder();

            while ((l = reader.readLine()) != null) {
                sb.append(l);
            }

            reader.close();
            return sb.toString();
        } catch (IOException e) {
            return null;
        }
    }

    public static String getFileSuffix(File file) {
        return getFileSuffix(file.getAbsolutePath());
    }

    public static String getFileSuffix(String path) {
        try {
            int lastDotIndex = path.lastIndexOf('.');
            return path.substring(lastDotIndex + 1);
        } catch (Exception e) {
            return "";
        }
    }

    public static File getFileFromUri(Context context, Uri uri) {
        Log.d(TAG, "getFileFromUri called with URI: " + uri.toString());

        // Try to get the file path using the SAF method first
        String filePath = getFilePathFromUriUsingSAF(context, uri);
        if (filePath != null) {
            File file = new File(filePath);
            if (file.exists()) {
                return file;
            }
        }

        // If the SAF method fails, try to open the URI directly
        try {
            InputStream inputStream = context.getContentResolver().openInputStream(uri);
            if (inputStream != null) {
                // Create a temporary file to store the contents
                File tempFile = File.createTempFile("restore_", ".tmp", context.getCacheDir());
                try (FileOutputStream outputStream = new FileOutputStream(tempFile)) {
                    StreamUtils.copy(inputStream, outputStream);
                }
                return tempFile;
            }
        } catch (IOException e) {
            Log.e(TAG, "Failed to open URI: " + uri.toString(), e);
        }

        // If all else fails, return null
        return null;
    }
    public static String getUriFileName(Context context, Uri uri) {
        String fileName = null;
        Cursor cursor = context.getContentResolver().query(uri, null, null, null, null);

        if (cursor != null && cursor.moveToFirst()) {
            int nameIndex = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME);
            if (nameIndex != -1)
                fileName = cursor.getString(nameIndex);
            cursor.close();
        }

        return fileName;
    }

    public static boolean saveBitmapToFile(Bitmap bitmap, File file) {
        try (FileOutputStream out = new FileOutputStream(file)) {
            // Compress the bitmap and write to the specified file
            bitmap.compress(Bitmap.CompressFormat.PNG, 100, out);
            out.flush();
            return true;
        } catch (IOException e) {
            Log.e(TAG, "Error saving bitmap to file: " + file.getAbsolutePath(), e);
            return false;
        }
    }

    public static boolean writeToBinaryFile(String filename, int position, int data) {
        try (RandomAccessFile file = new RandomAccessFile(filename, "rw")) {
           file.seek(position);
           file.write(data);
           return true;
        } catch (IOException e) {
            Log.e(TAG, "Failed to write data " + data + " at " + position + " to " + filename);
            return false;
        }
    }

}
