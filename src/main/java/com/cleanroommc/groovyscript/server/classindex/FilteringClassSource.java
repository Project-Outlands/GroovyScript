/*
 * Copyright (c) 2022-2026 CleanroomMC contributors
 * SPDX-License-Identifier: LGPL-3.0-only
 */

package com.cleanroommc.groovyscript.server.classindex;

import com.cleanroommc.groovyscript.api.GroovyBlacklist;
import com.cleanroommc.groovyscript.sandbox.security.GroovySecurityManager;
import net.prominic.groovyls.classindex.ClassDetail;
import net.prominic.groovyls.classindex.ClassHeader;
import net.prominic.groovyls.classindex.ClassSource;
import net.prominic.groovyls.classindex.Member;
import net.prominic.groovyls.classindex.MemberRef;
import org.jetbrains.annotations.Nullable;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

/**
 * Applies the script sandbox's class and member visibility rules to a class source.
 */
public final class FilteringClassSource implements ClassSource {

    private static final String[] HIDDEN_PACKAGE_PREFIXES = {
            "com.sun.",
            "jdk.",
            "sun."
    };

    private final ClassSource delegate;
    private final GroovySecurityManager security;

    public FilteringClassSource(ClassSource delegate, GroovySecurityManager security) {
        this.delegate = delegate;
        this.security = security;
    }

    @Override
    public @Nullable ClassHeader classInfo(String internalName) {
        ClassHeader header = delegate.classInfo(internalName);
        return header != null && isAllowed(header) ? header : null;
    }

    @Override
    public List<ClassHeader> allClasses() {
        List<ClassHeader> result = new ArrayList<>();
        for (ClassHeader header : delegate.allClasses()) {
            if (isAllowed(header)) {
                result.add(header);
            }
        }
        return result;
    }

    @Override
    public List<ClassHeader> classesInPackage(String packagePrefix) {
        List<ClassHeader> result = new ArrayList<>();
        for (ClassHeader header : delegate.classesInPackage(packagePrefix)) {
            if (isAllowed(header)) {
                result.add(header);
            }
        }
        return result;
    }

    @Override
    public List<ClassHeader> classesWithPrefix(String internalPrefix) {
        List<ClassHeader> result = new ArrayList<>();
        for (ClassHeader header : delegate.classesWithPrefix(internalPrefix)) {
            if (isAllowed(header)) {
                result.add(header);
            }
        }
        return result;
    }

    @Override
    public List<ClassHeader> classesBySimpleNamePrefix(String simpleNamePrefix) {
        List<ClassHeader> result = new ArrayList<>();
        for (ClassHeader header : delegate.classesBySimpleNamePrefix(simpleNamePrefix)) {
            if (isAllowed(header)) {
                result.add(header);
            }
        }
        return result;
    }

    @Override
    public List<String> packages() {
        List<String> result = new ArrayList<>();
        for (String packageName : delegate.packages()) {
            if (!isHiddenPackage(packageName) && security.isValidPackage(packageName + ".__placeholder")) {
                result.add(packageName);
            }
        }
        return result;
    }

    @Override
    public List<Member> membersOf(String internalName) {
        ClassHeader header = delegate.classInfo(internalName);
        if (header == null || !isAllowed(header)) {
            return List.of();
        }
        List<Member> result = new ArrayList<>();
        for (Member member : delegate.membersOf(internalName)) {
            if (isAllowed(header, member)) {
                result.add(member);
            }
        }
        return result;
    }

    @Override
    public ClassDetail detailOf(String internalName) {
        ClassHeader header = delegate.classInfo(internalName);
        if (header == null || !isAllowed(header)) {
            return ClassDetail.EMPTY;
        }
        ClassDetail detail = delegate.detailOf(internalName);
        if (detail.members().isEmpty()) {
            return detail;
        }
        Map<String, ClassDetail.MemberDetail> allowed = new LinkedHashMap<>();
        for (Member member : delegate.membersOf(internalName)) {
            if (!isAllowed(header, member)) {
                continue;
            }
            ClassDetail.MemberDetail memberDetail = detail.members().get(member.key());
            if (memberDetail != null) {
                allowed.put(member.key(), memberDetail);
            }
        }
        return new ClassDetail(
                detail.signature(), detail.inner(), detail.enclosing(), detail.sourceFile(), Map.copyOf(allowed));
    }

    @Override
    public List<String> supertypes(String internalName) {
        return isAllowed(delegate.classInfo(internalName)) ? delegate.supertypes(internalName) : List.of();
    }

    @Override
    public Optional<String> srgToMcp(String owner, String name, String descriptor) {
        ClassHeader header = delegate.classInfo(owner);
        return header != null && isAllowed(header) ? delegate.srgToMcp(owner, name, descriptor) : Optional.empty();
    }

    @Override
    public List<MemberRef> mcpToSrg(String owner, String mcpName, @Nullable String descriptor) {
        ClassHeader header = delegate.classInfo(owner);
        if (header == null || !isAllowed(header)) {
            return List.of();
        }
        List<MemberRef> result = new ArrayList<>();
        for (MemberRef ref : delegate.mcpToSrg(owner, mcpName, descriptor)) {
            for (Member member : delegate.membersOf(owner)) {
                if (member.name().equals(ref.name()) && member.descriptor().equals(ref.descriptor())
                        && member.method() == ref.method() && isAllowed(header, member)) {
                    result.add(ref);
                    break;
                }
            }
        }
        return result;
    }

    @Override
    public void close() {
        delegate.close();
    }

    private boolean isAllowed(@Nullable ClassHeader header) {
        if (header == null || isHiddenPackage(header.className())) {
            return false;
        }
        String className = header.className();
        if (security.getWhiteListedClasses().contains(className)) {
            return true;
        }
        if (security.getBannedClasses().contains(className) || !security.isValidPackage(className)) {
            return false;
        }
        for (ClassHeader.Annotation annotation : header.annotations()) {
            if (isBlacklist(annotation) && className.equals(annotation.member())) {
                return false;
            }
        }
        return true;
    }

    private static boolean isHiddenPackage(String className) {
        for (String prefix : HIDDEN_PACKAGE_PREFIXES) {
            if (className.startsWith(prefix)) {
                return true;
            }
        }
        return false;
    }

    private boolean isAllowed(ClassHeader header, Member member) {
        if (isBlacklistedMember(header, member)) {
            return false;
        }
        if (!member.method()) {
            return true;
        }
        if (isMethodBanned(header.className(), member.name())) {
            return false;
        }
        for (String supertype : delegate.supertypes(header.internalName())) {
            if (isMethodBanned(supertype.replace('/', '.'), member.name())) {
                return false;
            }
        }
        return true;
    }

    private boolean isMethodBanned(String owner, String method) {
        Set<String> banned = security.getBannedMethods().get(owner);
        return banned != null && banned.contains(method);
    }

    private boolean isBlacklistedMember(ClassHeader header, Member member) {
        String expected = member.method() ? member.name() + member.descriptor() : member.name();
        for (ClassHeader.Annotation annotation : header.annotations()) {
            if (isBlacklist(annotation) && expected.equals(annotation.member())) {
                return true;
            }
        }
        return false;
    }

    private static boolean isBlacklist(ClassHeader.Annotation annotation) {
        return GroovyBlacklist.class.getName().equals(annotation.name());
    }
}
