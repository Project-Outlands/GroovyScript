/*
 * Copyright (c) 2022-2026 CleanroomMC contributors
 * SPDX-License-Identifier: LGPL-3.0-only
 */

package net.prominic.groovyls.classindex;

import org.jetbrains.annotations.Nullable;

import java.util.Map;

/**
 * Optional class-file detail used for richer signatures and source names.
 */
public record ClassDetail(
        @Nullable String signature,
        @Nullable Inner inner,
        @Nullable Enclosing enclosing,
        @Nullable String sourceFile,
        Map<String, MemberDetail> members) {

    public static final ClassDetail EMPTY = new ClassDetail(null, null, null, null, Map.of());

    public record Inner(@Nullable String outer, @Nullable String innerName, int access) {}

    public record Enclosing(
            String owner,
            @Nullable String name,
            @Nullable String descriptor) {}

    public record MemberDetail(
            @Nullable String signature,
            @Nullable String[] exceptions,
            @Nullable String constantValue) {}
}
