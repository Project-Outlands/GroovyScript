/*
 * Copyright (c) 2022-2026 CleanroomMC contributors
 * SPDX-License-Identifier: LGPL-3.0-only
 */

package net.prominic.groovyls.classindex;

import org.jetbrains.annotations.Nullable;

import java.util.List;
import java.util.Optional;

/**
 * A read-only view of the classes visible to the Groovy language server.
 *
 * <p>Implementations must not load classes. Live reflection, when needed, belongs to the caller. Names are kept in
 * JVM internal form ({@code net/minecraft/World}) so the same view can be backed by the loader index, a directory, the
 * JDK module system, or an exported file index.</p>
 */
public interface ClassSource extends AutoCloseable {

    @Nullable
    ClassHeader classInfo(String internalName);

    List<ClassHeader> allClasses();

    List<ClassHeader> classesInPackage(String packagePrefix);

    List<ClassHeader> classesWithPrefix(String internalPrefix);

    List<ClassHeader> classesBySimpleNamePrefix(String simpleNamePrefix);

    List<String> packages();

    List<Member> membersOf(String internalName);

    ClassDetail detailOf(String internalName);

    List<String> supertypes(String internalName);

    Optional<String> srgToMcp(String owner, String name, String descriptor);

    List<MemberRef> mcpToSrg(String owner, String mcpName, @Nullable String descriptor);

    default boolean isSameOrSubtypeOf(String type, String other) {
        return type.equals(other) || supertypes(type).contains(other);
    }

    @Override
    default void close() {}
}
