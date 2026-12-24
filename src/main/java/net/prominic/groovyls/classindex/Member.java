/*
 * Copyright (c) 2022-2026 CleanroomMC contributors
 * SPDX-License-Identifier: LGPL-3.0-only
 */

package net.prominic.groovyls.classindex;

import org.objectweb.asm.Opcodes;

/**
 * A field or method exactly as a class file declares it.
 */
public record Member(
        String name,
        String descriptor,
        int access,
        boolean method) {

    public boolean isField() {
        return !method;
    }

    public boolean isStatic() {
        return (access & Opcodes.ACC_STATIC) != 0;
    }

    public boolean isPublic() {
        return (access & Opcodes.ACC_PUBLIC) != 0;
    }

    public String key() {
        return key(name, descriptor, method);
    }

    public static String key(String name, String descriptor, boolean method) {
        return method ? name + descriptor : name;
    }
}
