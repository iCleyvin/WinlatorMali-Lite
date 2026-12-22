package com.winlator.cmod.core;

/** What the player is told when a game session ends on its own. */
public final class SessionEnd {
    public enum Kind {
        /** Nothing to say: the player asked to leave, or the game closed normally after showing its window. */
        NONE,
        NOT_STARTED,
        /** Wine started, but no program was ever seen in the session: its file is gone, or it ended at once. */
        NEVER_RAN,
        ENDED_BEFORE_WINDOW,
        KILLED,
        /**
         * It showed its window and Wine ended normally, but the game crashed: the session runs the game under
         * "wine explorer /desktop", whose exit code stays 0 when the game inside it dies.
         */
        CRASHED
    }

    private SessionEnd() {}

    public static Kind classify(boolean userRequestedExit, boolean startError, boolean firstWindowShown, int status, boolean crashed, boolean neverRan) {
        if (userRequestedExit) return Kind.NONE;
        if (startError) return Kind.NOT_STARTED;
        if (neverRan && !crashed) return Kind.NEVER_RAN;
        if (!firstWindowShown) return Kind.ENDED_BEFORE_WINDOW;
        if (status < 0 || status > 128) return Kind.KILLED;
        return crashed ? Kind.CRASHED : Kind.NONE;
    }
}
