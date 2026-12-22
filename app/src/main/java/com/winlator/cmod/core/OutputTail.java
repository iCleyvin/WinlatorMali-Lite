package com.winlator.cmod.core;

/** The last lines a program printed, to explain to the player why it stopped. Thread-safe. */
public final class OutputTail {
    private static final int MAX_LINE = 300;
    private final String[] lines;
    private int next, count;
    private String lastLine;
    private int repeats;
    private int openReaders;
    private String crashLine;

    public OutputTail(int maxLines) {
        lines = new String[maxLines];
    }

    public synchronized void add(String line) {
        if (line == null || line.trim().isEmpty()) return;
        if (line.length() > MAX_LINE) line = line.substring(0, MAX_LINE) + "…";
        // Kept apart: winedbg's dump after it is longer than the tail, and would push it out.
        if (crashLine == null && isCrashLine(line)) crashLine = line;
        if (count > 0 && line.equals(lastLine)) {
            // The same line again (Wine repeats some notices many times): one line with a count, not a screenful.
            repeats++;
            lines[(next - 1 + lines.length) % lines.length] = line + " (×" + (repeats + 1) + ")";
            return;
        }
        lastLine = line;
        repeats = 0;
        lines[next] = line;
        next = (next + 1) % lines.length;
        if (count < lines.length) count++;
    }

    /**
     * Wine's own words for a program that crashed: its notices when it hands an unhandled exception or a missing
     * function to the debugger, and winedbg's summary. Proton prints them only while some debug class is on: the
     * session's quiet WINEDEBUG keeps one on for this (XServerDisplayActivity.QUIET_WINEDEBUG). Nothing wider:
     * "fixme:" and "err:" lines also say "Unhandled" about things that do not stop a game.
     */
    public static boolean isCrashLine(String line) {
        return line.startsWith("wine: Unhandled ")
            || line.startsWith("wine: Unimplemented function ")
            || (line.startsWith("wine: Call from ") && line.contains("unimplemented function"))
            || line.startsWith("Unhandled exception: ");
    }

    /** The first crash line the program printed, even if it has since left the tail; null if none. */
    public synchronized String crashLine() {
        return crashLine;
    }

    /** A reader of the program's output is about to start; it calls readerDone() when its stream ends. */
    public synchronized void readerStarted() {
        openReaders++;
    }

    public synchronized void readerDone() {
        if (openReaders > 0) openReaders--;
        notifyAll();
    }

    /**
     * The program has ended, but its readers may not have taken in its last lines yet: the end of a process and the
     * reading of what it printed race (a quick death often won, and the player read "it printed no messages").
     * Waits until every reader has reached the end of its stream, at most {@code timeoutMs} (a child still holding
     * the output, as wineserver can, keeps it open); returns whether they all had.
     */
    public synchronized boolean awaitReaders(long timeoutMs) {
        long end = System.currentTimeMillis() + timeoutMs;
        while (openReaders > 0) {
            long left = end - System.currentTimeMillis();
            if (left <= 0) return false;
            try {
                wait(left);
            }
            catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                return false;
            }
        }
        return true;
    }

    public synchronized boolean isEmpty() {
        return count == 0;
    }

    /** Oldest first, one per line. */
    public synchronized String text() {
        StringBuilder sb = new StringBuilder();
        int start = (next - count + lines.length) % lines.length;
        for (int i = 0; i < count; i++) {
            if (sb.length() > 0) sb.append('\n');
            sb.append(lines[(start + i) % lines.length]);
        }
        return sb.toString();
    }
}
