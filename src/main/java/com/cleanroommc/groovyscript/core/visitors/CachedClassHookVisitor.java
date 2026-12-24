/*
 * Copyright (c) 2022-2026 CleanroomMC contributors
 * SPDX-License-Identifier: LGPL-3.0-only
 */

package com.cleanroommc.groovyscript.core.visitors;

import org.objectweb.asm.MethodVisitor;
import org.objectweb.asm.Opcodes;

/**
 * Replaces the typed {@code initValue()} body of Groovy's {@code CachedClass} lazy references.
 *
 * <p>Groovy 6 compiles these methods as a stream pipeline with several {@code invokedynamic}
 * instructions. The old visitors replaced every {@code invokedynamic} independently, which produced
 * invalid stack frames. Replacing the whole method keeps the transformation independent of the
 * lambda shape used by the Groovy compiler.</p>
 */
final class CachedClassHookVisitor implements Opcodes {

    private static final String GROOVY_CODE_FACTORY =
            "com/cleanroommc/groovyscript/sandbox/transformer/GroovyCodeFactory";
    private static final String CACHED_CLASS = "org/codehaus/groovy/reflection/CachedClass";

    private CachedClassHookVisitor() {}

    static MethodVisitor replace(MethodVisitor target, String innerClass, String hookName, String returnType) {
        return new MethodVisitor(ASM5) {
            @Override
            public void visitEnd() {
                target.visitCode();
                target.visitVarInsn(ALOAD, 0);
                target.visitFieldInsn(GETFIELD, innerClass, "this$0", "L" + CACHED_CLASS + ";");
                target.visitMethodInsn(
                        INVOKESTATIC,
                        GROOVY_CODE_FACTORY,
                        hookName,
                        "(L" + CACHED_CLASS + ";)Ljava/security/PrivilegedAction;",
                        false);
                target.visitMethodInsn(
                        INVOKEINTERFACE,
                        "java/security/PrivilegedAction",
                        "run",
                        "()Ljava/lang/Object;",
                        true);
                target.visitTypeInsn(CHECKCAST, returnType);
                target.visitInsn(ARETURN);
                target.visitMaxs(1, 1);
                target.visitEnd();
            }
        };
    }
}
