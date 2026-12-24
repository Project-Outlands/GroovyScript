/*
 * Copyright (c) 2022-2026 CleanroomMC contributors
 * SPDX-License-Identifier: LGPL-3.0-only
 */

package com.cleanroommc.groovyscript.core.mixin.groovy;

import com.cleanroommc.groovyscript.sandbox.mapper.GroovyDeobfMapper;
import net.minecraftforge.fml.relauncher.FMLLaunchHandler;
import org.codehaus.groovy.ast.*;
import org.codehaus.groovy.ast.Parameter;
import org.codehaus.groovy.ast.expr.ConstantExpression;
import org.codehaus.groovy.ast.expr.Expression;
import org.codehaus.groovy.ast.stmt.ReturnStatement;
import org.codehaus.groovy.reflection.ReflectionUtils;
import org.codehaus.groovy.vmplugin.v8.Java8;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Overwrite;
import org.spongepowered.asm.mixin.Shadow;

import java.lang.annotation.Annotation;
import java.lang.reflect.*;
import java.util.Map;
import java.util.function.Supplier;

@Mixin(value = Java8.class, remap = false)
public abstract class Java8Mixin {

    @Shadow
    protected abstract ClassNode makeClassNode(CompileUnit cu, Type t, Class<?> c);

    @Shadow
    protected abstract void setAnnotationMetaData(Annotation[] annotations, AnnotatedNode target);

    @Shadow
    protected abstract Parameter[] makeParameters(CompileUnit cu, Type[] types, Class<?>[] cls, Annotation[][] parameterAnnotations, Member member);

    @Shadow
    protected abstract ClassNode[] makeClassNodes(CompileUnit cu, Type[] types, Class<?>[] cls);

    @Shadow
    protected abstract Annotation[][] getConstructorParameterAnnotations(Constructor<?> constructor);

    @Shadow
    protected abstract void makeInterfaceTypes(CompileUnit cu, ClassNode classNode, Class<?> clazz);

    @Shadow
    protected abstract void makePermittedSubclasses(CompileUnit cu, ClassNode classNode, Class<?> clazz);

    @Shadow
    protected abstract void makeRecordComponents(CompileUnit cu, ClassNode classNode, Class<?> clazz);

    @Shadow
    protected abstract GenericsType[] configureTypeParameters(TypeVariable<?>[] tp, AnnotatedNode declaration);

    @Shadow
    @Final
    private static boolean TYPE_ANNOTATIONS;

    @Shadow
    protected abstract Expression getValue(Field field);

    @Shadow
    protected abstract ClassNode applyTypeAnnotations(Supplier<AnnotatedType> annotatedType, ClassNode classNode);

    @Shadow
    protected abstract void applyExceptionTypeAnnotations(Executable member, ClassNode[] exceptions);

    /**
     * @author brachy84
     * @reason remapping minecraft fields and methods
     */
    @Overwrite
    public void configureClassNode(final CompileUnit compileUnit, final ClassNode classNode) {
        try {
            Class<?> clazz = classNode.getTypeClass();
            Map<String, String> deobfFields = FMLLaunchHandler.isDeobfuscatedEnvironment() ? null : GroovyDeobfMapper.getDeobfFields(clazz);
            Field[] fields = clazz.getDeclaredFields();
            for (Field f : fields) {
                ClassNode rt = makeClassNode(compileUnit, f.getGenericType(), f.getType());
                if (TYPE_ANNOTATIONS) rt = applyTypeAnnotations(f::getAnnotatedType, rt);
                String name = deobfFields != null ? deobfFields.getOrDefault(f.getName(), f.getName()) : f.getName();
                FieldNode fn = new FieldNode(name, f.getModifiers(), rt, classNode, getValue(f));
                setAnnotationMetaData(f.getAnnotations(), fn);
                classNode.addField(fn);
            }

            Map<String, String> deobfMethods = FMLLaunchHandler.isDeobfuscatedEnvironment() ? null : GroovyDeobfMapper.getDeobfMethods(clazz);
            Method[] methods = ReflectionUtils.getDeclaredMethodsSorted(clazz);
            for (Method m : methods) {
                ClassNode rt = makeClassNode(compileUnit, m.getGenericReturnType(), m.getReturnType());
                if (TYPE_ANNOTATIONS) rt = applyTypeAnnotations(m::getAnnotatedReturnType, rt);
                Parameter[] params = makeParameters(compileUnit, m.getGenericParameterTypes(), m.getParameterTypes(), m.getParameterAnnotations(), m);
                ClassNode[] exceptions = makeClassNodes(compileUnit, m.getGenericExceptionTypes(), m.getExceptionTypes());
                applyExceptionTypeAnnotations(m, exceptions);
                String name = deobfMethods != null ? deobfMethods.getOrDefault(m.getName(), m.getName()) : m.getName();
                MethodNode mn = new MethodNode(name, m.getModifiers(), rt, params, exceptions, null);
                setAnnotationMetaData(m.getAnnotations(), mn);
                if (m.getDefaultValue() != null) {
                    mn.setAnnotationDefault(true); // GROOVY-10862
                    mn.setCode(new ReturnStatement(new ConstantExpression(m.getDefaultValue(), true)));
                }
                mn.setGenericsTypes(configureTypeParameters(m.getTypeParameters(), mn));
                mn.setSynthetic(m.isSynthetic());
                classNode.addMethod(mn);
            }

            Constructor<?>[] constructors = ReflectionUtils.getDeclaredConstructorsSorted(clazz);
            for (Constructor<?> c : constructors) {
                Parameter[] params = makeParameters(compileUnit, c.getGenericParameterTypes(), c.getParameterTypes(), getConstructorParameterAnnotations(c), c);
                ClassNode[] exceptions = makeClassNodes(compileUnit, c.getGenericExceptionTypes(), c.getExceptionTypes());
                applyExceptionTypeAnnotations(c, exceptions);
                ConstructorNode cn = classNode.addConstructor(c.getModifiers(), params, exceptions, null);
                setAnnotationMetaData(c.getAnnotations(), cn);
                GenericsType[] constructorTypeParameters = configureTypeParameters(c.getTypeParameters(), cn);
                if (constructorTypeParameters != null) {
                    cn.setGenericsTypes(constructorTypeParameters);
                }
            }

            Class<?> sc = clazz.getSuperclass();
            if (sc != null) {
                ClassNode superClass = makeClassNode(compileUnit, clazz.getGenericSuperclass(), sc);
                if (TYPE_ANNOTATIONS) superClass = applyTypeAnnotations(clazz::getAnnotatedSuperclass, superClass);
                classNode.setUnresolvedSuperClass(superClass);
            }
            makeInterfaceTypes(compileUnit, classNode, clazz);
            makePermittedSubclasses(compileUnit, classNode, clazz);
            makeRecordComponents(compileUnit, classNode, clazz);
            setAnnotationMetaData(clazz.getAnnotations(), classNode);

            PackageNode packageNode = classNode.getPackage();
            if (packageNode != null) {
                setAnnotationMetaData(clazz.getPackage().getAnnotations(), packageNode);
            }
        } catch (NoClassDefFoundError e) {
            throw new NoClassDefFoundError("Unable to configure " + classNode.getName() + " due to missing dependency " + e.getMessage());
        } catch (TypeNotPresentException e) {
            throw new NoClassDefFoundError("Unable to configure " + classNode.getName() + " due to missing dependency " + e.typeName());
        } catch (GenericSignatureFormatError | MalformedParameterizedTypeException e) {
            throw new RuntimeException("Unable to configure " + classNode.getName() + " due to malformed type info", e);
        }
    }
}
