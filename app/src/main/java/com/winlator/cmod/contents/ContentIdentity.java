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
        // A runtime in imagefs/opt came without a profile, so without a build of its own: a bare version number could
        // pass for several entries ("proton-11.0-3-arm64ec" for Proton (v20) and GE-Proton (v14)). Only its exact
        // folder name counts; else the catalog row offers it again, and installing it then ends as "already installed".
        if (isInOpt(installed)) return installed.installDir.getName().toLowerCase(Locale.ROOT).equals(typedName(catalog));
        String name = key(installed.verName);
        if (name.isEmpty()) return false;
        if (!name.equals(key(catalog.verName)) && !name.equals(key(catalog.packageVerName))) return false;
        // The build number tells builds of one version apart; when the catalog or the package gives none, the name
        // alone decides.
        return catalog.verCode <= 0 || installed.verCode <= 0 || installed.verCode == catalog.verCode;
    }

    /** The full name of a catalog entry: type, name and build ("proton-9.0-arm64ec", "proton-11.0-3-arm64ec-20"). */
    static String typedName(ContentProfile catalog) {
        String prefix = catalog.type == ContentProfile.ContentType.CONTENT_TYPE_PROTON ? "proton-" : "wine-";
        return prefix + key(catalog.verName) + (catalog.verCode > 0 ? "-" + catalog.verCode : "");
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
