/*
 * Copyright (c) 2022-2026 CleanroomMC contributors
 * SPDX-License-Identifier: LGPL-3.0-only
 */

package com.cleanroommc.groovyscript.server.classindex;

import net.minecraftforge.fml.common.discovery.cache.ClassScanRecord;
import net.minecraftforge.fml.common.discovery.cache.MemberDetail;
import net.minecraftforge.fml.common.discovery.cache.MemberRecord;
import net.minecraftforge.fml.common.discovery.index.ClassIndex;
import net.minecraftforge.fml.common.discovery.index.LoadIndex;
import net.minecraftforge.fml.common.discovery.index.MemberRef;
import net.prominic.groovyls.classindex.ClassHeader;
import net.prominic.groovyls.classindex.ClassSource;
import net.prominic.groovyls.classindex.Member;
import org.jetbrains.annotations.Nullable;

import java.io.File;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.NavigableMap;
import java.util.Objects;
import java.util.Optional;
import java.util.TreeMap;
import java.util.TreeSet;

/**
 * Backs the language-server class view with the loader's already-built index.
 *
 * <p>The loader remains the authority for class-path order and cross-archive supertypes. This adapter only adds the
 * aggregate views completion needs: all classes, packages, and simple-name prefixes.</p>
 */
public final class LoaderClassSource implements ClassSource {

    private final LoadIndex index;
    private final List<File> archives;
    private final List<ClassHeader> allClasses;
    private final NavigableMap<String, ClassHeader> byInternalName;
    private final ClassHeader[] bySimpleName;
    private final List<String> packages;

    public LoaderClassSource(LoadIndex index) {
        this(index, index.order().stream().filter(archive -> !archive.isDirectory()).toList());
    }

    public LoaderClassSource(LoadIndex index, List<File> archives) {
        this.index = Objects.requireNonNull(index, "index");
        this.archives = archives.stream().map(File::getAbsoluteFile).toList();
        Map<String, ClassHeader> classes = new LinkedHashMap<>();
        TreeSet<String> packageNames = new TreeSet<>();
        for (File archive : this.archives) {
            ClassIndex archiveIndex = index.indexOf(archive);
            if (archiveIndex == null) {
                continue;
            }
            for (ClassScanRecord record : archiveIndex.all()) {
                ClassHeader header = toClassHeader(record);
                if (classes.putIfAbsent(header.internalName(), header) == null && !header.packageName().isEmpty()) {
                    packageNames.add(header.packageName());
                }
            }
        }
        this.allClasses = List.copyOf(classes.values());
        this.byInternalName = new TreeMap<>();
        for (ClassHeader header : allClasses) {
            byInternalName.put(header.internalName(), header);
        }
        this.bySimpleName = allClasses.stream()
                .sorted(Comparator.comparing(ClassHeader::simpleName).thenComparing(ClassHeader::internalName))
                .toArray(ClassHeader[]::new);
        this.packages = List.copyOf(packageNames);
    }

    public List<File> archives() {
        return archives;
    }

    @Override
    public @Nullable ClassHeader classInfo(String internalName) {
        ClassHeader known = byInternalName.get(internalName);
        if (known != null) {
            return known;
        }
        for (File archive : archives) {
            ClassIndex archiveIndex = index.indexOf(archive);
            ClassScanRecord record = archiveIndex == null ? null : archiveIndex.byName(internalName);
            if (record != null) {
                return toClassHeader(record);
            }
        }
        return null;
    }

    @Override
    public List<ClassHeader> allClasses() {
        return allClasses;
    }

    @Override
    public List<ClassHeader> classesInPackage(String packagePrefix) {
        Map<String, ClassHeader> found = new LinkedHashMap<>();
        for (File archive : archives) {
            ClassIndex archiveIndex = index.indexOf(archive);
            if (archiveIndex == null) {
                continue;
            }
            for (ClassScanRecord record : archiveIndex.inPackage(packagePrefix)) {
                found.putIfAbsent(record.internalName(), toClassHeader(record));
            }
        }
        return List.copyOf(found.values());
    }

    @Override
    public List<ClassHeader> classesWithPrefix(String internalPrefix) {
        Map<String, ClassHeader> found = new LinkedHashMap<>();
        for (File archive : archives) {
            ClassIndex archiveIndex = index.indexOf(archive);
            if (archiveIndex == null) {
                continue;
            }
            for (ClassScanRecord record : archiveIndex.withPrefix(internalPrefix)) {
                found.putIfAbsent(record.internalName(), toClassHeader(record));
            }
        }
        return List.copyOf(found.values());
    }

    @Override
    public List<ClassHeader> classesBySimpleNamePrefix(String simpleNamePrefix) {
        if (simpleNamePrefix.isEmpty()) {
            return allClasses;
        }
        int position = lowerBound(simpleNamePrefix);
        List<ClassHeader> result = new ArrayList<>();
        while (position < bySimpleName.length && bySimpleName[position].simpleName().startsWith(simpleNamePrefix)) {
            result.add(bySimpleName[position++]);
        }
        return result;
    }

    @Override
    public List<String> packages() {
        return packages;
    }

    @Override
    public List<Member> membersOf(String internalName) {
        if (classInfo(internalName) == null) {
            return List.of();
        }
        return Arrays.stream(index.membersOf(internalName))
                .map(LoaderClassSource::toMember)
                .toList();
    }

    @Override
    public net.prominic.groovyls.classindex.ClassDetail detailOf(String internalName) {
        return toClassDetail(index.detailOf(internalName));
    }

    @Override
    public List<String> supertypes(String internalName) {
        return index.supertypes(internalName);
    }

    @Override
    public Optional<String> srgToMcp(String owner, String name, String descriptor) {
        return index.srgToMcp(owner, name, descriptor);
    }

    @Override
    public List<net.prominic.groovyls.classindex.MemberRef> mcpToSrg(
            String owner, String mcpName, @Nullable String descriptor) {
        List<net.prominic.groovyls.classindex.MemberRef> result = new ArrayList<>();
        for (MemberRef member : index.mcpToSrg(owner, mcpName, descriptor)) {
            result.add(new net.prominic.groovyls.classindex.MemberRef(
                    member.owner(), member.name(), member.descriptor(), member.method()));
        }
        return result;
    }

    private int lowerBound(String prefix) {
        int low = 0;
        int high = bySimpleName.length;
        while (low < high) {
            int middle = (low + high) >>> 1;
            if (bySimpleName[middle].simpleName().compareTo(prefix) < 0) {
                low = middle + 1;
            } else {
                high = middle;
            }
        }
        return low;
    }

    public static ClassHeader toClassHeader(ClassScanRecord record) {
        ClassHeader.Annotation[] annotations = new ClassHeader.Annotation[record.annotations().length];
        for (int i = 0; i < annotations.length; i++) {
            ClassScanRecord.Annotation annotation = record.annotations()[i];
            annotations[i] = new ClassHeader.Annotation(
                    annotation.annotationName(), annotation.member(), annotation.values());
        }
        return new ClassHeader(
                record.internalName(),
                record.classVersion(),
                record.superName(),
                record.access(),
                record.interfaces().clone(),
                annotations);
    }

    public static Member toMember(MemberRecord record) {
        return new Member(record.name(), record.descriptor(), record.access(), record.method());
    }

    public static net.prominic.groovyls.classindex.ClassDetail toClassDetail(
            net.minecraftforge.fml.common.discovery.cache.ClassDetail detail) {
        if (detail.isEmpty()) {
            return net.prominic.groovyls.classindex.ClassDetail.EMPTY;
        }
        Map<String, net.prominic.groovyls.classindex.ClassDetail.MemberDetail> members = new LinkedHashMap<>();
        for (Map.Entry<String, MemberDetail> entry : detail.members().entrySet()) {
            MemberDetail member = entry.getValue();
            members.put(entry.getKey(), new net.prominic.groovyls.classindex.ClassDetail.MemberDetail(
                    member.signature(),
                    member.exceptions() == null ? null : member.exceptions().clone(),
                    member.constantValue()));
        }
        net.prominic.groovyls.classindex.ClassDetail.Inner inner = detail.inner() == null ? null
                : new net.prominic.groovyls.classindex.ClassDetail.Inner(
                        detail.inner().outer(), detail.inner().innerName(), detail.inner().access());
        net.prominic.groovyls.classindex.ClassDetail.Enclosing enclosing = detail.enclosing() == null ? null
                : new net.prominic.groovyls.classindex.ClassDetail.Enclosing(
                        detail.enclosing().owner(), detail.enclosing().name(), detail.enclosing().descriptor());
        return new net.prominic.groovyls.classindex.ClassDetail(
                detail.signature(), inner, enclosing, detail.sourceFile(), Map.copyOf(members));
    }
}
