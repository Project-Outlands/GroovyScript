/*
 * Copyright (c) 2022-2026 CleanroomMC contributors
 * SPDX-License-Identifier: LGPL-3.0-only
 */

package net.prominic.groovyls.classindex;

import org.jetbrains.annotations.Nullable;

import java.util.Locale;

public final class ClassSourceUtils {

    private ClassSourceUtils() {}

    public static String toInternalName(String className) {
        return className.replace('.', '/');
    }

    public static String toClassName(String internalName) {
        return internalName.replace('/', '.');
    }

    public static String toPackagePrefix(@Nullable String packageName) {
        if (packageName == null || packageName.isEmpty()) {
            return "";
        }
        return packageName.replace('.', '/') + '/';
    }

    public static String packagePrefixOf(String internalName) {
        int slash = internalName.lastIndexOf('/');
        return slash < 0 ? "" : internalName.substring(0, slash + 1);
    }

    public static String simpleNameOf(String internalName) {
        int slash = internalName.lastIndexOf('/');
        String name = slash < 0 ? internalName : internalName.substring(slash + 1);
        int dollar = name.lastIndexOf('$');
        return dollar < 0 ? name : name.substring(dollar + 1);
    }

    public static boolean startsWithIgnoreCase(String value, String prefix) {
        return value.toLowerCase(Locale.ENGLISH).startsWith(prefix.toLowerCase(Locale.ENGLISH));
    }
}
