/*
 * Copyright (c) 2022-2026 CleanroomMC contributors
 * SPDX-License-Identifier: LGPL-3.0-only
 */

package net.prominic.groovyls.classindex;

import org.jetbrains.annotations.Nullable;
import org.objectweb.asm.Opcodes;

import java.util.Map;

/**
 * The loader-independent part of a class header needed by completion and documentation.
 */
public record ClassHeader(
        String internalName,
        int classVersion,
        @Nullable String superName,
        int access,
        String[] interfaces,
        Annotation[] annotations) {

    public record Annotation(
            String name,
            @Nullable String member,
            @Nullable Map<String, Object> values) {}

    public String className() {
        return internalName.replace('/', '.');
    }

    public String simpleName() {
        int slash = internalName.lastIndexOf('/');
        String name = slash < 0 ? internalName : internalName.substring(slash + 1);
        int dollar = name.lastIndexOf('$');
        return dollar < 0 ? name : name.substring(dollar + 1);
    }

    public String packageName() {
        int slash = internalName.lastIndexOf('/');
        return slash < 0 ? "" : internalName.substring(0, slash).replace('/', '.');
    }

    public boolean isInterface() {
        return (access & Opcodes.ACC_INTERFACE) != 0;
    }

    public boolean isEnum() {
        return (access & Opcodes.ACC_ENUM) != 0;
    }

    public boolean isAnnotation() {
        return (access & Opcodes.ACC_ANNOTATION) != 0;
    }

    public boolean isPublic() {
        return (access & Opcodes.ACC_PUBLIC) != 0;
    }
}
