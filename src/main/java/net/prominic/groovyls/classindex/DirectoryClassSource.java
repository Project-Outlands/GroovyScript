/*
 * Copyright (c) 2022-2026 CleanroomMC contributors
 * SPDX-License-Identifier: LGPL-3.0-only
 */

package net.prominic.groovyls.classindex;

import org.jetbrains.annotations.Nullable;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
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
import java.util.stream.Stream;

/**
 * A class source for a development classpath directory. Class files are enumerated once and parsed on demand.
 */
public final class DirectoryClassSource implements ClassSource {

    private static final Logger LOGGER = Logger.getLogger(DirectoryClassSource.class.getName());

    private final Path root;
    private final Map<String, Path> files = new ConcurrentHashMap<>();
    private final Map<String, AsmClassParser.ParsedClass> parsed = new ConcurrentHashMap<>();
    private final List<String> classNames;
    private final List<String> bySimpleName;
    private final List<String> packages;

    public DirectoryClassSource(Path root) {
        this.root = root.toAbsolutePath().normalize();
        if (Files.isDirectory(this.root)) {
            try (Stream<Path> walk = Files.walk(this.root)) {
                walk.filter(Files::isRegularFile)
                        .filter(path -> path.getFileName().toString().endsWith(".class"))
                        .forEach(path -> files.put(internalName(path), path));
            } catch (IOException e) {
                throw new UncheckedIOException("Could not enumerate class directory " + this.root, e);
            }
        }
        this.classNames = files.keySet().stream().sorted().toList();
        this.bySimpleName = files.keySet().stream()
                .sorted(Comparator.comparing(ClassSourceUtils::simpleNameOf).thenComparing(name -> name))
                .toList();
        this.packages = files.keySet().stream()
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
        for (int position = lowerBoundInternal(classNames, internalPrefix); position < classNames.size(); position++) {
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
        Path file = files.get(internalName);
        if (file == null) {
            return null;
        }
        try {
            AsmClassParser.ParsedClass value = AsmClassParser.parse(Files.readAllBytes(file));
            parsed.put(internalName, value);
            return value;
        } catch (IOException | RuntimeException e) {
            LOGGER.log(Level.WARNING, "Could not read class file " + file, e);
            return null;
        }
    }

    private String internalName(Path file) {
        String relative = root.relativize(file).toString().replace('\\', '/');
        if (relative.startsWith("META-INF/versions/")) {
            int slash = relative.indexOf('/', "META-INF/versions/".length());
            if (slash >= 0) {
                relative = relative.substring(slash + 1);
            }
        }
        return relative.substring(0, relative.length() - ".class".length());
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

    private static int lowerBoundInternal(List<String> values, String prefix) {
        return lowerBound(values, prefix, false);
    }

    private static int lowerBoundSimple(List<String> values, String prefix) {
        return lowerBound(values, prefix, true);
    }

    private static int lowerBound(List<String> values, String prefix, boolean simpleName) {
        int low = 0;
        int high = values.size();
        while (low < high) {
            int middle = (low + high) >>> 1;
            String value = values.get(middle);
            String key = simpleName ? ClassSourceUtils.simpleNameOf(value) : value;
            if (key.compareTo(prefix) < 0) {
                low = middle + 1;
            } else {
                high = middle;
            }
        }
        return low;
    }
}
