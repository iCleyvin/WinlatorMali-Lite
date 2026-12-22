package com.winlator.cmod.contents;

import java.io.File;
import java.util.Locale;

/**
 * Winlator Mali Lite: whether a catalog entry and an installed content are the same build. A catalog names a build its
 * own way ("Proton-10.0-4-arm64ec (v20)") while the package installs under the name in its own profile.json
 * ("10.0-4-arm64ec", code 20), so names are compared without the type prefix and without the catalog's label.
 */
public final class ContentIdentity {
    private ContentIdentity() {}

    public static boolean isSame(ContentProfile installed, ContentProfile catalog) {
        if (installed == null || catalog == null || installed.type != catalog.type) return false;
        String name = key(installed.verName);
        if (name.isEmpty()) return false;
        if (!name.equals(key(catalog.verName)) && !name.equals(key(catalog.packageVerName))) return false;
        // The build number tells builds of one version apart. A catalog that gives none, or a runtime in imagefs/opt
        // (installed without a profile, so without a number of its own), is matched by its name alone.
        return catalog.verCode <= 0 || isInOpt(installed) || installed.verCode == catalog.verCode;
    }

    static boolean isInOpt(ContentProfile installed) {
        File parent = installed.installDir != null ? installed.installDir.getParentFile() : null;
        return parent != null && parent.getName().equals("opt");
    }

    /** "Proton-10.0-4-arm64ec (v20)" and "10.0-4-arm64ec" both give "10.0-4-arm64ec". */
    static String key(String name) {
        if (name == null) return "";
        String key = name.trim().toLowerCase(Locale.ROOT);
        key = key.replaceAll("\\s*\\([^()]*\\)\\s*$", "");
        key = key.replaceFirst("^(proton|wine|dxvk|d7vk|vkd3d|box64|wowbox64|fexcore|fex)[-_ ]+", "");
        return key.trim();
    }
}
