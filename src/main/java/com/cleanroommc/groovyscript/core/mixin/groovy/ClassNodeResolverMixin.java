/*
 * Copyright (c) 2022-2026 CleanroomMC contributors
 * SPDX-License-Identifier: LGPL-3.0-only
 */

package com.cleanroommc.groovyscript.core.mixin.groovy;

import com.cleanroommc.groovyscript.sandbox.transformer.AsmDecompileHelper;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import groovy.lang.GroovyClassLoader;
import org.codehaus.groovy.ast.decompiled.ClassStub;
import org.codehaus.groovy.control.ClassNodeResolver;
import org.codehaus.groovy.control.CompilationUnit;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;

import java.net.URL;

@Mixin(value = ClassNodeResolver.class, remap = false)
public abstract class ClassNodeResolverMixin {

    /**
     * Groovy 6 moved decompiled-class lookup into {@code readClassFile}. Keep using the
     * loader-aware decompiler so Forge transformers and side removal are applied before
     * Groovy builds its AST.
     */
    @WrapOperation(
            method = "readClassFile",
            at = @At(
                    value = "INVOKE",
                    target = "Lorg/codehaus/groovy/ast/decompiled/AsmDecompiler;parseClass(Ljava/net/URL;)Lorg/codehaus/groovy/ast/decompiled/ClassStub;"))
    private static ClassStub parseClass(URL url, Operation<ClassStub> original, String name,
                                        CompilationUnit compilationUnit, GroovyClassLoader loader,
                                        boolean failOnParse) {
        ClassStub stub = AsmDecompileHelper.findDecompiledClass(name);
        return stub != null ? stub : original.call(url);
    }
}
