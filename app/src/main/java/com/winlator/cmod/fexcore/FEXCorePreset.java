package com.winlator.cmod.fexcore;

import androidx.annotation.NonNull;

public class FEXCorePreset {
    public static final String STABILITY = "STABILITY";
    public static final String COMPATIBILITY = "COMPATIBILITY";
    public static final String INTERMEDIATE = "INTERMEDIATE";
    // Winlator Mali Lite: Intermediate with FEX's fast (64-bit) x87 maths. On a Helio G99 with Proton 9 arm64ec it took
    // a 32-bit game from about 18 to 23-27 fps without the freezes PERFORMANCE_TSO had; a game that relies on exact
    // 80-bit x87 results (physics, collisions) can still use INTERMEDIATE.
    public static final String INTERMEDIATE_X87 = "INTERMEDIATE_X87";
    public static final String PERFORMANCE = "PERFORMANCE";
    public static final String PERFORMANCE_X87_OFF = "PERFORMANCE_X87_OFF";
    public static final String PERFORMANCE_TSO = "PERFORMANCE_TSO";
    public static final String UNREAL_ENGINE_3 = "UNREAL_ENGINE_3";
    public static final String DENUVO = "DENUVO";
    public static final String CUSTOM = "CUSTOM";
    /** What a new container starts with. A saved container keeps the preset written in its .container. */
    public static final String DEFAULT = INTERMEDIATE_X87;
    public final String id;
    public final String name;

    public FEXCorePreset(String id, String name) {
        this.id = id;
        this.name = name;
    }

    public boolean isCustom() {
        return id.startsWith(CUSTOM);
    }

    @NonNull
    @Override
    public String toString() {
        return name;
    }
}
