/*
 * Copyright (c) 2022-2026 CleanroomMC contributors
 * SPDX-License-Identifier: LGPL-3.0-only
 */

package net.prominic.groovyls.classindex;

import org.jetbrains.annotations.Nullable;

import java.io.IOException;
import java.lang.module.ModuleReference;
import java.lang.module.ModuleReader;
import java.lang.module.ResolvedModule;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.logging.Level;
import java.util.logging.Logger;

/**
 * A class source for the JDK's boot modules. Enumeration is cheap; class files are opened and parsed only when a
 * completion or documentation query needs them.
 */
public final class JrtClassSource implements ClassSource {

    private static final Logger LOGGER = Logger.getLogger(JrtClassSource.class.getName());

    private final Map<String, ModuleReference> modulesByClass = new ConcurrentHashMap<>();
    private final Map<String, AsmClassParser.ParsedClass> parsed = new ConcurrentHashMap<>();
    private final List<String> classNames;
    private final List<String> bySimpleName;
    private final List<String> packages;

    public JrtClassSource() {
        for (Module module : ModuleLayer.boot().modules()) {
            Optional<ResolvedModule> resolved = module.getLayer().configuration().findModule(module.getName());
            if (resolved.isEmpty()) {
                continue;
            }
            ModuleReference reference = resolved.get().reference();
            try (ModuleReader reader = reference.open()) {
                for (String entry : reader.list().toList()) {
                    if (!entry.endsWith(".class") || entry.equals("module-info.class")) {
                        continue;
                    }
                    modulesByClass.putIfAbsent(
                            entry.substring(0, entry.length() - ".class".length()), reference);
                }
            } catch (IOException e) {
                LOGGER.log(Level.WARNING, "Could not enumerate JDK module " + module.getName(), e);
            }
        }
        this.classNames = modulesByClass.keySet().stream().sorted().toList();
        this.bySimpleName = modulesByClass.keySet().stream()
                .sorted(Comparator.comparing(ClassSourceUtils::simpleNameOf).thenComparing(name -> name))
                .toList();
        this.packages = modulesByClass.keySet().stream()
                .map(ClassSourceUtils::packagePrefixOf)
                .filter(prefix -> !prefix.isEmpty())
                .map(prefix -> prefix.substring(0, prefix.length() - 1).replace('/', '.'))
                .distinct()
                .sorted()
                .toList();
    }

    @Override
    public @Nullable ClassHeader classInfo(String internalName) {
        AsmClassParser.ParsedClass value = parse(internalName);
        return value == null ? null : value.header();
    }

    @Override
    public List<ClassHeader> allClasses() {
        List<ClassHeader> result = new ArrayList<>(classNames.size());
        for (String name : classNames) {
            ClassHeader header = classInfo(name);
            if (header != null) {
                result.add(header);
            }
        }
        return result;
    }

    @Override
    public List<ClassHeader> classesInPackage(String packagePrefix) {
        List<ClassHeader> result = new ArrayList<>();
        for (String name : classNames) {
            if (!ClassSourceUtils.packagePrefixOf(name).equals(packagePrefix)) {
                continue;
            }
            ClassHeader header = classInfo(name);
            if (header != null) {
                result.add(header);
            }
        }
        return result;
    }

    @Override
    public List<ClassHeader> classesWithPrefix(String internalPrefix) {
        List<ClassHeader> result = new ArrayList<>();
        for (int position = lowerBound(classNames, internalPrefix); position < classNames.size(); position++) {
            String name = classNames.get(position);
            if (!name.startsWith(internalPrefix)) {
                break;
            }
            ClassHeader header = classInfo(name);
            if (header != null) {
                result.add(header);
            }
        }
        return result;
    }

    @Override
    public List<ClassHeader> classesBySimpleNamePrefix(String simpleNamePrefix) {
        if (simpleNamePrefix.isEmpty()) {
            return allClasses();
        }
        List<ClassHeader> result = new ArrayList<>();
        for (int position = lowerBoundSimple(bySimpleName, simpleNamePrefix); position < bySimpleName.size(); position++) {
            String name = bySimpleName.get(position);
            if (!ClassSourceUtils.simpleNameOf(name).startsWith(simpleNamePrefix)) {
                break;
            }
            ClassHeader header = classInfo(name);
            if (header != null) {
                result.add(header);
            }
        }
        return result;
    }

    @Override
    public List<String> packages() {
        return packages;
    }

    @Override
    public List<Member> membersOf(String internalName) {
        AsmClassParser.ParsedClass value = parse(internalName);
        return value == null ? List.of() : value.members();
    }

    @Override
    public ClassDetail detailOf(String internalName) {
        AsmClassParser.ParsedClass value = parse(internalName);
        return value == null ? ClassDetail.EMPTY : value.detail();
    }

    @Override
    public List<String> supertypes(String internalName) {
        if (classInfo(internalName) == null) {
            return List.of();
        }
        List<String> result = new ArrayList<>();
        Set<String> seen = new LinkedHashSet<>();
        seen.add(internalName);
        ArrayDeque<String> pending = new ArrayDeque<>();
        enqueueParents(classInfo(internalName), pending, seen);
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
        return Optional.empty();
    }

    @Override
    public List<MemberRef> mcpToSrg(String owner, String mcpName, @Nullable String descriptor) {
        return List.of();
    }

    private @Nullable AsmClassParser.ParsedClass parse(String internalName) {
        AsmClassParser.ParsedClass known = parsed.get(internalName);
        if (known != null) {
            return known;
        }
        ModuleReference reference = modulesByClass.get(internalName);
        if (reference == null) {
            return null;
        }
        try (ModuleReader reader = reference.open();
                var input = reader.open(internalName + ".class").orElseThrow()) {
            AsmClassParser.ParsedClass value = AsmClassParser.parse(input.readAllBytes());
            parsed.put(internalName, value);
            return value;
        } catch (IOException | RuntimeException e) {
            LOGGER.log(Level.WARNING, "Could not read JDK class " + internalName, e);
            return null;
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

    private static int lowerBoundSimple(List<String> values, String prefix) {
        int low = 0;
        int high = values.size();
        while (low < high) {
            int middle = (low + high) >>> 1;
            if (ClassSourceUtils.simpleNameOf(values.get(middle)).compareTo(prefix) < 0) {
                low = middle + 1;
            } else {
                high = middle;
            }
        }
        return low;
    }

    private static int lowerBound(List<String> values, String prefix) {
        int low = 0;
        int high = values.size();
        while (low < high) {
            int middle = (low + high) >>> 1;
            if (values.get(middle).compareTo(prefix) < 0) {
                low = middle + 1;
            } else {
                high = middle;
            }
        }
        return low;
    }
}
