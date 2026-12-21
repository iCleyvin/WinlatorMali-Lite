package com.winlator.cmod.core;

/** The last lines a program printed, to explain to the player why it stopped. Thread-safe. */
public final class OutputTail {
    private static final int MAX_LINE = 300;
    private final String[] lines;
    private int next, count;
    private String lastLine;
    private int repeats;

    public OutputTail(int maxLines) {
        lines = new String[maxLines];
    }

    public synchronized void add(String line) {
        if (line == null || line.trim().isEmpty()) return;
        if (line.length() > MAX_LINE) line = line.substring(0, MAX_LINE) + "…";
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
