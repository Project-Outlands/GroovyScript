/*
 * Copyright (c) 2022-2026 CleanroomMC contributors
 * SPDX-License-Identifier: LGPL-3.0-only
 */

package net.prominic.groovyls.classindex;

import org.jetbrains.annotations.Nullable;
import org.objectweb.asm.AnnotationVisitor;
import org.objectweb.asm.ClassReader;
import org.objectweb.asm.ClassVisitor;
import org.objectweb.asm.FieldVisitor;
import org.objectweb.asm.MethodVisitor;
import org.objectweb.asm.Opcodes;
import org.objectweb.asm.Type;

import java.io.IOException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Small ASM reader shared by directory and JRT class sources. It reads headers, members and the annotation/detail
 * attributes the language server uses, but never method bodies.
 */
public final class AsmClassParser {

    private AsmClassParser() {}

    public static ParsedClass parse(byte[] bytes) throws IOException {
        Collector collector = new Collector();
        new ClassReader(bytes).accept(collector, ClassReader.SKIP_CODE | ClassReader.SKIP_FRAMES);
        return collector.finish();
    }

    public record ParsedClass(
            ClassHeader header,
            List<Member> members,
            ClassDetail detail) {}

    private record EnumValue(String descriptor, String value) {}

    private record NestedAnnotation(String descriptor, Map<String, Object> values) {}

    private static final class Collector extends ClassVisitor {

        private final List<AnnotationBuilder> annotations = new ArrayList<>();
        private final List<Member> members = new ArrayList<>();
        private final Map<String, ClassDetail.MemberDetail> memberDetails = new LinkedHashMap<>();

        private String name;
        private String signature;
        private String superName;
        private String[] interfaces = new String[0];
        private int access;
        private int version;
        private String sourceFile;
        private ClassDetail.Inner inner;
        private ClassDetail.Enclosing enclosing;

        private Collector() {
            super(Opcodes.ASM9);
        }

        @Override
        public void visit(int version, int access, String name, String signature, String superName, String[] interfaces) {
            this.version = version;
            this.access = access;
            this.name = name;
            this.signature = signature;
            this.superName = superName;
            this.interfaces = interfaces == null ? new String[0] : interfaces.clone();
        }

        @Override
        public void visitSource(String source, String debug) {
            this.sourceFile = source;
        }

        @Override
        public void visitOuterClass(String owner, String methodName, String methodDescriptor) {
            this.enclosing = new ClassDetail.Enclosing(owner, methodName, methodDescriptor);
        }

        @Override
        public void visitInnerClass(String innerName, String outerName, String simpleName, int innerAccess) {
            if (name != null && name.equals(innerName)) {
                this.inner = new ClassDetail.Inner(outerName, simpleName, innerAccess);
            }
        }

        @Override
        public AnnotationVisitor visitAnnotation(String descriptor, boolean visible) {
            AnnotationBuilder builder = new AnnotationBuilder(descriptor, className());
            annotations.add(builder);
            return builder;
        }

        @Override
        public FieldVisitor visitField(int access, String name, String descriptor, String signature, Object value) {
            members.add(new Member(name, descriptor, access, false));
            ClassDetail.MemberDetail detail = memberDetail(signature, null, value);
            if (detail != null) {
                memberDetails.put(Member.key(name, descriptor, false), detail);
            }
            return new FieldVisitor(Opcodes.ASM9) {
                @Override
                public AnnotationVisitor visitAnnotation(String annotationDescriptor, boolean visible) {
                    AnnotationBuilder builder = new AnnotationBuilder(annotationDescriptor, name);
                    annotations.add(builder);
                    return builder;
                }
            };
        }

        @Override
        public MethodVisitor visitMethod(
                int access, String name, String descriptor, String signature, String[] exceptions) {
            members.add(new Member(name, descriptor, access, true));
            ClassDetail.MemberDetail detail = memberDetail(signature, exceptions, null);
            if (detail != null) {
                memberDetails.put(Member.key(name, descriptor, true), detail);
            }
            return new MethodVisitor(Opcodes.ASM9) {
                @Override
                public AnnotationVisitor visitAnnotation(String annotationDescriptor, boolean visible) {
                    AnnotationBuilder builder = new AnnotationBuilder(annotationDescriptor, name + descriptor);
                    annotations.add(builder);
                    return builder;
                }
            };
        }

        private ParsedClass finish() {
            ClassHeader header = new ClassHeader(
                    name,
                    version,
                    superName,
                    access,
                    interfaces,
                    annotations.stream().map(AnnotationBuilder::annotation).toArray(ClassHeader.Annotation[]::new));
            ClassDetail detail = new ClassDetail(
                    signature,
                    inner,
                    enclosing,
                    sourceFile,
                    memberDetails.isEmpty() ? Map.of() : Map.copyOf(memberDetails));
            return new ParsedClass(header, List.copyOf(members), detail);
        }

        private String className() {
            return name.replace('/', '.');
        }
    }

    private static @Nullable ClassDetail.MemberDetail memberDetail(
            @Nullable String signature, @Nullable String[] exceptions, @Nullable Object value) {
        String[] thrown = exceptions == null || exceptions.length == 0 ? null : exceptions.clone();
        String constant = constantOf(value);
        if (signature == null && thrown == null && constant == null) {
            return null;
        }
        return new ClassDetail.MemberDetail(signature, thrown, constant);
    }

    private static @Nullable String constantOf(@Nullable Object value) {
        if (value instanceof String text) {
            return text;
        }
        if (value instanceof Integer || value instanceof Long || value instanceof Short || value instanceof Byte
                || value instanceof Float || value instanceof Double) {
            return String.valueOf(value);
        }
        if (value instanceof Character character) {
            return String.valueOf(character);
        }
        if (value instanceof Boolean flag) {
            return String.valueOf(flag);
        }
        return null;
    }

    private static final class AnnotationBuilder extends AnnotationVisitor {

        private final String descriptor;
        private final String member;
        private final Map<String, Object> values = new LinkedHashMap<>();
        private final ClassHeader.Annotation annotation;

        private AnnotationBuilder(String descriptor, String member) {
            super(Opcodes.ASM9);
            this.descriptor = descriptor;
            this.member = member;
            this.annotation = new ClassHeader.Annotation(annotationName(descriptor), member, null);
        }

        private ClassHeader.Annotation annotation() {
            return new ClassHeader.Annotation(annotation.name(), annotation.member(), Map.copyOf(values));
        }

        @Override
        public void visit(String name, Object value) {
            values.put(name, value);
        }

        @Override
        public void visitEnum(String name, String enumDescriptor, String enumValue) {
            values.put(name, new EnumValue(enumDescriptor, enumValue));
        }

        @Override
        public AnnotationVisitor visitAnnotation(String name, String nestedDescriptor) {
            AnnotationBuilder nested = new AnnotationBuilder(nestedDescriptor, null);
            return new AnnotationVisitor(Opcodes.ASM9) {
                @Override
                public void visit(String key, Object value) {
                    nested.values.put(key, value);
                }

                @Override
                public void visitEnum(String key, String enumDescriptor, String enumValue) {
                    nested.values.put(key, new EnumValue(enumDescriptor, enumValue));
                }

                @Override
                public AnnotationVisitor visitAnnotation(String key, String childDescriptor) {
                    AnnotationBuilder child = new AnnotationBuilder(childDescriptor, null);
                    return child;
                }

                @Override
                public AnnotationVisitor visitArray(String key) {
                    return arrayVisitor(nested.values, key);
                }

                @Override
                public void visitEnd() {
                    values.put(name, new NestedAnnotation(nestedDescriptor, Map.copyOf(nested.values)));
                }
            };
        }

        @Override
        public AnnotationVisitor visitArray(String name) {
            return arrayVisitor(values, name);
        }

        private static AnnotationVisitor arrayVisitor(Map<String, Object> target, String name) {
            List<Object> array = new ArrayList<>();
            return arrayElementVisitor(array, () -> target.put(name, List.copyOf(array)));
        }

        private static AnnotationVisitor arrayElementVisitor(List<Object> array, Runnable onEnd) {
            return new AnnotationVisitor(Opcodes.ASM9) {
                @Override
                public void visit(String ignored, Object value) {
                    array.add(value);
                }

                @Override
                public void visitEnum(String ignored, String enumDescriptor, String enumValue) {
                    array.add(new EnumValue(enumDescriptor, enumValue));
                }

                @Override
                public AnnotationVisitor visitAnnotation(String ignored, String nestedDescriptor) {
                    return new AnnotationBuilder(nestedDescriptor, null);
                }

                @Override
                public AnnotationVisitor visitArray(String ignored) {
                    List<Object> nested = new ArrayList<>();
                    return arrayElementVisitor(nested, () -> array.add(List.copyOf(nested)));
                }

                @Override
                public void visitEnd() {
                    onEnd.run();
                }
            };
        }

        @Override
        public void visitEnd() {}
    }

    private static String annotationName(String descriptor) {
        return Type.getType(descriptor).getClassName();
    }
}
