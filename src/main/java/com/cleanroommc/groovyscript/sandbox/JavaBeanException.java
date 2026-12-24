/*
 * Copyright (c) 2022-2026 CleanroomMC contributors
 * SPDX-License-Identifier: LGPL-3.0-only
 */

package com.cleanroommc.groovyscript.sandbox;

import com.cleanroommc.groovyscript.api.GroovyLog;
import com.cleanroommc.groovyscript.core.SideOnlyConfig;
import groovy.lang.MetaClassImpl;
import net.minecraftforge.fml.common.discovery.cache.MemberRecord;
import net.minecraftforge.fml.common.discovery.index.LoadIndex;
import org.objectweb.asm.Type;

import java.util.ArrayList;
import java.util.List;

public class JavaBeanException extends RuntimeException {

    public final Throwable parent;
    public final MetaClassImpl metaClass;
    public final List<String> failingMembers;

    private JavaBeanException(Throwable parent, MetaClassImpl metaClass, List<String> failingMembers) {
        super("An error occurred while trying to gather java properties for class " + metaClass.getTheClass().getName());
        this.parent = parent;
        this.metaClass = metaClass;
        this.failingMembers = failingMembers;
    }

    public void logError(String script) {
        GroovyLog.Msg msg = GroovyLog.msg("Script '{}' ran into an error while loading class '{}'", script, this.metaClass.getTheClass().getName())
                .error();
        if (this.failingMembers.isEmpty()) {
            msg.add("no failing members could be found");
        } else {
            msg.add("Found {} failing members. GroovyScript will add these to sideOnlyGenerated.json to attempt to fix it.", this.failingMembers.size());
            msg.add("Please restart the game. If the EXACT SAME ERROR still appears, report the issue to the mod authors.");
            SideOnlyConfig.addAutoDetectedFailingMembers(this.metaClass.getTheClass(), this.failingMembers);
            SideOnlyConfig.writeGeneratedConfig();
        }
        msg.post();
    }

    public static JavaBeanException of(Throwable parent, MetaClassImpl metaClass) {
        return new JavaBeanException(parent, metaClass, findFailingMembers(metaClass.getTheClass()));
    }

    private static List<String> findFailingMembers(Class<?> c) {
        List<String> failingMembers = new ArrayList<>();
        LoadIndex index = LoadIndex.active();
        if (index == null) {
            return failingMembers;
        }
        String internalName = c.getName().replace('.', '/');
        for (MemberRecord member : index.membersOf(internalName)) {
            String display = member.method() ? member.name() + "()" : member.name();
            try {
                if (member.method()) {
                    Class<?>[] parameters = parameterTypes(member.descriptor());
                    if (member.name().equals("<init>")) {
                        c.getDeclaredConstructor(parameters);
                    } else {
                        c.getDeclaredMethod(member.name(), parameters);
                    }
                } else {
                    c.getDeclaredField(member.name());
                }
            } catch (Throwable t) {
                // A member listed by the index that reflection cannot resolve is exactly the side-only failure
                // this diagnostic is looking for.
                failingMembers.add(display);
            }
        }
        return failingMembers;
    }

    private static Class<?>[] parameterTypes(String descriptor) throws ClassNotFoundException {
        Type[] arguments = Type.getArgumentTypes(descriptor);
        Class<?>[] parameters = new Class<?>[arguments.length];
        for (int i = 0; i < arguments.length; i++) {
            parameters[i] = resolveType(arguments[i]);
        }
        return parameters;
    }

    private static Class<?> resolveType(Type type) throws ClassNotFoundException {
        return switch (type.getSort()) {
            case Type.BYTE -> byte.class;
            case Type.BOOLEAN -> boolean.class;
            case Type.CHAR -> char.class;
            case Type.SHORT -> short.class;
            case Type.INT -> int.class;
            case Type.FLOAT -> float.class;
            case Type.LONG -> long.class;
            case Type.DOUBLE -> double.class;
            case Type.VOID -> void.class;
            case Type.ARRAY -> Class.forName(type.getDescriptor().replace('/', '.'), false,
                    JavaBeanException.class.getClassLoader());
            default -> Class.forName(type.getClassName(), false, JavaBeanException.class.getClassLoader());
        };
    }
}
