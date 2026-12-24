/*
 * Copyright (c) 2022-2026 CleanroomMC contributors
 * SPDX-License-Identifier: LGPL-3.0-only
 */

package net.prominic.groovyls.classindex;

import org.jetbrains.annotations.Nullable;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.TreeSet;

/**
 * Combines class sources in classpath order. The first source that knows a name wins, matching class loader lookup.
 */
public final class CompositeClassSource implements ClassSource {

    private final List<ClassSource> sources;

    public CompositeClassSource(List<ClassSource> sources) {
        this.sources = List.copyOf(sources);
    }

    public List<ClassSource> sources() {
        return sources;
    }

    @Override
    public @Nullable ClassHeader classInfo(String internalName) {
        for (ClassSource source : sources) {
            ClassHeader header = source.classInfo(internalName);
            if (header != null) {
                return header;
            }
        }
        return null;
    }

    @Override
    public List<ClassHeader> allClasses() {
        Map<String, ClassHeader> found = new LinkedHashMap<>();
        for (ClassSource source : sources) {
            for (ClassHeader header : source.allClasses()) {
                found.putIfAbsent(header.internalName(), header);
            }
        }
        return List.copyOf(found.values());
    }

    @Override
    public List<ClassHeader> classesInPackage(String packagePrefix) {
        Map<String, ClassHeader> found = new LinkedHashMap<>();
        for (ClassSource source : sources) {
            for (ClassHeader header : source.classesInPackage(packagePrefix)) {
                found.putIfAbsent(header.internalName(), header);
            }
        }
        return List.copyOf(found.values());
    }

    @Override
    public List<ClassHeader> classesWithPrefix(String internalPrefix) {
        Map<String, ClassHeader> found = new LinkedHashMap<>();
        for (ClassSource source : sources) {
            for (ClassHeader header : source.classesWithPrefix(internalPrefix)) {
                found.putIfAbsent(header.internalName(), header);
            }
        }
        return List.copyOf(found.values());
    }

    @Override
    public List<ClassHeader> classesBySimpleNamePrefix(String simpleNamePrefix) {
        Map<String, ClassHeader> found = new LinkedHashMap<>();
        for (ClassSource source : sources) {
            for (ClassHeader header : source.classesBySimpleNamePrefix(simpleNamePrefix)) {
                found.putIfAbsent(header.internalName(), header);
            }
        }
        return List.copyOf(found.values());
    }

    @Override
    public List<String> packages() {
        Set<String> found = new TreeSet<>();
        for (ClassSource source : sources) {
            found.addAll(source.packages());
        }
        return List.copyOf(found);
    }

    @Override
    public List<Member> membersOf(String internalName) {
        for (ClassSource source : sources) {
            if (source.classInfo(internalName) != null) {
                return source.membersOf(internalName);
            }
        }
        return List.of();
    }

    @Override
    public ClassDetail detailOf(String internalName) {
        for (ClassSource source : sources) {
            if (source.classInfo(internalName) != null) {
                return source.detailOf(internalName);
            }
        }
        return ClassDetail.EMPTY;
    }

    @Override
    public List<String> supertypes(String internalName) {
        ClassHeader root = classInfo(internalName);
        if (root == null) {
            return List.of();
        }
        List<String> result = new ArrayList<>();
        Set<String> seen = new LinkedHashSet<>();
        seen.add(internalName);
        ArrayDeque<String> pending = new ArrayDeque<>();
        enqueueParents(root, pending, seen);
        while (!pending.isEmpty()) {
            String current = pending.removeFirst();
            result.add(current);
            ClassHeader header = classInfo(current);
            if (header != null) {
                enqueueParents(header, pending, seen);
            }
        }
        return result;
    }

    @Override
    public Optional<String> srgToMcp(String owner, String name, String descriptor) {
        for (ClassSource source : sources) {
            Optional<String> mapped = source.srgToMcp(owner, name, descriptor);
            if (mapped.isPresent()) {
                return mapped;
            }
        }
        return Optional.empty();
    }

    @Override
    public List<MemberRef> mcpToSrg(String owner, String mcpName, @Nullable String descriptor) {
        Map<String, MemberRef> found = new LinkedHashMap<>();
        for (ClassSource source : sources) {
            for (MemberRef member : source.mcpToSrg(owner, mcpName, descriptor)) {
                found.putIfAbsent(member.owner() + "|" + member.name() + member.descriptor() + "|" + member.method(), member);
            }
        }
        return List.copyOf(found.values());
    }

    @Override
    public void close() {
        for (ClassSource source : sources) {
            try {
                source.close();
            } catch (RuntimeException ignored) {
                // Closing one source must not prevent the others from releasing their resources.
            }
        }
    }

    private static void enqueueParents(@Nullable ClassHeader header, ArrayDeque<String> pending, Set<String> seen) {
        if (header == null) {
            return;
        }
        if (header.superName() != null && seen.add(header.superName())) {
            pending.addLast(header.superName());
        }
        for (String anInterface : header.interfaces()) {
            if (seen.add(anInterface)) {
                pending.addLast(anInterface);
            }
        }
    }
}
