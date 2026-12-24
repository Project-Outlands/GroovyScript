/*
 * Copyright (c) 2022-2026 CleanroomMC contributors
 * SPDX-License-Identifier: LGPL-3.0-only
 */

package com.cleanroommc.groovyscript.server;

import com.cleanroommc.groovyscript.GroovyScript;
import com.cleanroommc.groovyscript.sandbox.GroovyScriptSandbox;
import com.cleanroommc.groovyscript.sandbox.security.GroovySecurityManager;
import com.cleanroommc.groovyscript.server.classindex.ClassSourceFactory;
import com.cleanroommc.groovyscript.server.classindex.FilteringClassSource;
import net.minecraftforge.fml.common.discovery.index.LoadIndex;
import net.prominic.groovyls.classindex.ClassSource;
import net.prominic.groovyls.compiler.ILanguageServerContext;
import net.prominic.groovyls.compiler.documentation.DocumentationFactory;
import net.prominic.groovyls.compiler.documentation.GroovydocProvider;
import net.prominic.groovyls.util.FileContentsTracker;

public class GroovyScriptLanguageServerContext implements ILanguageServerContext {

    private final FileContentsTracker fileContentsTracker = new FileContentsTracker();

    private final DocumentationFactory documentationFactory = new DocumentationFactory(new GroovyScriptDocumentationProvider(), new GroovydocProvider());

    private final ClassSource classSource;

    public GroovyScriptLanguageServerContext() {
        LoadIndex index = LoadIndex.active();
        if (index == null) {
            throw new IllegalStateException("Outlands LoadIndex is not active; cannot start the GroovyScript language server");
        }
        this.classSource = new FilteringClassSource(
                ClassSourceFactory.fromLoadIndex(index), GroovySecurityManager.INSTANCE);
    }

    public ClassSource getClassSource() {
        return this.classSource;
    }

    public GroovyScriptSandbox getSandbox() {
        return GroovyScript.getSandbox();
    }

    @Override
    public FileContentsTracker getFileContentsTracker() {
        return fileContentsTracker;
    }

    @Override
    public DocumentationFactory getDocumentationFactory() {
        return documentationFactory;
    }
}
