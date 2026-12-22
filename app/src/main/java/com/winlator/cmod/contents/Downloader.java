package com.winlator.cmod.contents;

import java.io.BufferedReader;
import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;

public class Downloader {

    public interface DownloadProgressListener {
        void onProgress(long currentBytes, long totalBytes, int percent, float speedMBs);

        // Checked between chunks: true stops the download (it then counts as failed).
        default boolean isCancelled() {
            return false;
        }
    }

    public static boolean downloadFile(String address, File file) {
        return downloadFile(address, file, null);
    }

    // Winlator Mali Lite: why the last downloadFile on this thread returned false, in words the player can act on.
    private static final ThreadLocal<String> lastError = new ThreadLocal<>();

    /** Why the last downloadFile call on this thread failed (no network, HTTP status, storage...), or null. */
    public static String getLastError() {
        return lastError.get();
    }

    private static boolean fail(String reason) {
        lastError.set(reason);
        android.util.Log.e("Downloader", reason);
        return false;
    }

    public static boolean downloadFile(String address, File file, DownloadProgressListener listener) {
        lastError.remove();
        HttpURLConnection connection = null;
        InputStream input = null;
        OutputStream output = null;
        String host = address;
        long currentBytes = 0;
        try {
            URL url = new URL(address);
            host = url.getHost();
            connection = (HttpURLConnection) url.openConnection();
            connection.setRequestProperty("User-Agent", "Mozilla/5.0");
            connection.setConnectTimeout(20000);
            connection.setReadTimeout(60000);
            connection.connect();

            int status = connection.getResponseCode();
            if (status != HttpURLConnection.HTTP_OK) {
                String reason = connection.getResponseMessage();
                return fail("The server answered HTTP " + status + (reason != null && !reason.isEmpty() ? " (" + reason + ")" : "")
                    + " instead of the file.\n" + connection.getURL());
            }

            long totalBytes = connection.getContentLengthLong();
            File dir = file.getAbsoluteFile().getParentFile();
            long free = dir != null ? dir.getUsableSpace() : -1;
            if (totalBytes > 0 && free >= 0 && free < totalBytes)
                return fail("Not enough free space: the download is " + sizeText(totalBytes) + " and only "
                    + sizeText(free) + " is free. Free some space and try again.");

            input = connection.getInputStream();
            output = new FileOutputStream(file.getAbsolutePath());

            byte[] data = new byte[65536];
            int count;
            long startTime = System.currentTimeMillis();
            long lastUpdateTime = 0;

            while ((count = input.read(data)) != -1) {
                if (listener != null && listener.isCancelled()) return fail("Cancelled");
                try {
                    output.write(data, 0, count);
                } catch (java.io.IOException e) {
                    return fail(describeWriteError(e, file));
                }
                currentBytes += count;

                long now = System.currentTimeMillis();
                if (listener != null && (now - lastUpdateTime > 100 || currentBytes == totalBytes)) {
                    lastUpdateTime = now;
                    int percent = totalBytes > 0 ? (int) ((currentBytes * 100) / totalBytes) : -1;
                    float elapsedSec = (now - startTime) / 1000f;
                    float speedMBs = elapsedSec > 0 ? (currentBytes / (1024f * 1024f)) / elapsedSec : 0f;
                    listener.onProgress(currentBytes, totalBytes, percent, speedMBs);
                }
            }

            try {
                output.flush();
            } catch (java.io.IOException e) {
                return fail(describeWriteError(e, file));
            }
            if (totalBytes > 0 && currentBytes != totalBytes)
                return fail("The download stopped early: got " + sizeText(currentBytes) + " of " + sizeText(totalBytes)
                    + ". The connection dropped; try again.");
            return true;
        } catch (java.net.UnknownHostException e) {
            return fail("No network: could not find " + host + ". Check the Wi-Fi or mobile data.");
        } catch (java.net.SocketTimeoutException e) {
            return fail("The connection to " + host + " timed out" + (currentBytes > 0 ? " after " + sizeText(currentBytes) : "")
                + ": the network is too slow or dropped. Try again.");
        } catch (java.net.ConnectException | java.net.NoRouteToHostException e) {
            return fail("Could not connect to " + host + ": " + e.getMessage());
        } catch (javax.net.ssl.SSLException e) {
            return fail("The secure connection to " + host + " failed: " + e.getMessage()
                + "\nCheck the phone's date and time, or the network (a captive portal?).");
        } catch (Exception e) {
            return fail("Download from " + host + " failed" + (currentBytes > 0 ? " after " + sizeText(currentBytes) : "")
                + ": " + com.winlator.cmod.core.ErrorReport.describe(e));
        } finally {
            try {
                if (output != null) output.close();
                if (input != null) input.close();
                if (connection != null) connection.disconnect();
            } catch (Exception ignored) {}
        }
    }

    // As formatFileSize, but 0 is "0 KB": these are amounts in messages, not sizes that may be unknown.
    private static String sizeText(long bytes) {
        return bytes <= 0 ? "0 KB" : formatFileSize(bytes);
    }

    private static String describeWriteError(java.io.IOException e, File file) {
        String message = String.valueOf(e.getMessage());
        File dir = file.getAbsoluteFile().getParentFile();
        if (message.contains("ENOSPC") || message.contains("No space left"))
            return "No space left on the phone while saving the download (" + sizeText(dir != null ? dir.getUsableSpace() : 0)
                + " free). Free some space and try again.";
        return "Could not save the download to " + file + ": " + com.winlator.cmod.core.ErrorReport.describe(e);
    }

    public static String downloadString(String address) {
        lastError.remove();
        HttpURLConnection connection = null;
        InputStream input = null;
        BufferedReader reader = null;
        try {
            URL url = new URL(address);
            connection = (HttpURLConnection) url.openConnection();
            connection.setRequestProperty("User-Agent", "Mozilla/5.0");
            connection.setConnectTimeout(15000);
            connection.setReadTimeout(30000);
            connection.connect();

            int status = connection.getResponseCode();
            if (status != HttpURLConnection.HTTP_OK) {
                fail("The server answered HTTP " + status + " (" + connection.getResponseMessage() + ")");
                return null;
            }

            input = connection.getInputStream();
            reader = new BufferedReader(new InputStreamReader(input));
            StringBuilder sb = new StringBuilder();
            String line;
            while ((line = reader.readLine()) != null) {
                sb.append(line).append("\n");
            }
            return sb.toString();
        } catch (java.net.UnknownHostException e) {
            fail("No network (" + e.getMessage() + "). Check the Wi-Fi or mobile data.");
            return null;
        } catch (Exception e) {
            fail(com.winlator.cmod.core.ErrorReport.describe(e));
            return null;
        } finally {
            try {
                if (reader != null) reader.close();
                if (input != null) input.close();
                if (connection != null) connection.disconnect();
            } catch (Exception ignored) {}
        }
    }

    public static String formatFileSize(long bytes) {
        if (bytes <= 0) return "";
        if (bytes < 1024 * 1024) return String.format("%.1f KB", bytes / 1024f);
        if (bytes < 1024 * 1024 * 1024) return String.format("%.1f MB", bytes / (1024f * 1024f));
        return String.format("%.2f GB", bytes / (1024f * 1024f * 1024f));
    }
}