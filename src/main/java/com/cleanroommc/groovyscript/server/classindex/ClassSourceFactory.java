/*
 * Copyright (c) 2022-2026 CleanroomMC contributors
 * SPDX-License-Identifier: LGPL-3.0-only
 */

package com.cleanroommc.groovyscript.server.classindex;

import net.minecraftforge.fml.common.discovery.index.LoadIndex;
import net.prominic.groovyls.classindex.ClassSource;
import net.prominic.groovyls.classindex.CompositeClassSource;
import net.prominic.groovyls.classindex.DirectoryClassSource;
import net.prominic.groovyls.classindex.JrtClassSource;

import java.io.File;
import java.util.ArrayList;
import java.util.List;

/**
 * Builds the ordered class-source chain used by the in-game language server.
 */
public final class ClassSourceFactory {

    private ClassSourceFactory() {}

    public static CompositeClassSource fromLoadIndex(LoadIndex index) {
        List<ClassSource> sources = new ArrayList<>();
        sources.add(new JrtClassSource());
        List<File> archives = new ArrayList<>();
        for (File source : index.order()) {
            if (source.isDirectory()) {
                flushArchives(sources, index, archives);
                sources.add(new DirectoryClassSource(source.toPath()));
            } else {
                archives.add(source);
            }
        }
        flushArchives(sources, index, archives);
        return new CompositeClassSource(sources);
    }

    private static void flushArchives(List<ClassSource> sources, LoadIndex index, List<File> archives) {
        if (archives.isEmpty()) {
            return;
        }
        sources.add(new LoaderClassSource(index, List.copyOf(archives)));
        archives.clear();
    }
}
