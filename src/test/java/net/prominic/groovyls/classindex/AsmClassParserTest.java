package net.prominic.groovyls.classindex;

import org.junit.jupiter.api.Test;
import org.objectweb.asm.AnnotationVisitor;
import org.objectweb.asm.ClassWriter;
import org.objectweb.asm.FieldVisitor;
import org.objectweb.asm.MethodVisitor;
import org.objectweb.asm.Opcodes;
import org.objectweb.asm.Type;

import java.util.Arrays;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class AsmClassParserTest {

    @Test
    void parsesHeaderMembersAnnotationsAndDetail() throws Exception {
        ClassWriter writer = new ClassWriter(0);
        writer.visit(Opcodes.V25, Opcodes.ACC_PUBLIC | Opcodes.ACC_SUPER, "example/Sample", null,
                "java/lang/Object", new String[] {"example/Marker"});
        writer.visitSource("Sample.java", null);
        AnnotationVisitor annotation = writer.visitAnnotation("Lexample/Info;", true);
        annotation.visit("value", "class-value");
        annotation.visitEnd();

        FieldVisitor field = writer.visitField(Opcodes.ACC_PUBLIC | Opcodes.ACC_STATIC | Opcodes.ACC_FINAL,
                "VALUE", "Ljava/lang/String;", null, "constant");
        AnnotationVisitor fieldAnnotation = field.visitAnnotation("Lexample/Info;", true);
        fieldAnnotation.visit("value", "field-value");
        fieldAnnotation.visitEnd();
        field.visitEnd();

        MethodVisitor method = writer.visitMethod(Opcodes.ACC_PUBLIC | Opcodes.ACC_STATIC, "greet",
                "(Ljava/lang/String;)Ljava/lang/String;", null, new String[] {"java/io/IOException"});
        AnnotationVisitor methodAnnotation = method.visitAnnotation("Lexample/Info;", true);
        methodAnnotation.visit("value", "method-value");
        methodAnnotation.visitEnd();
        method.visitCode();
        method.visitVarInsn(Opcodes.ALOAD, 0);
        method.visitInsn(Opcodes.ARETURN);
        method.visitMaxs(1, 1);
        method.visitEnd();
        writer.visitEnd();

        AsmClassParser.ParsedClass parsed = AsmClassParser.parse(writer.toByteArray());
        ClassHeader header = parsed.header();
        assertEquals("example/Sample", header.internalName());
        assertEquals("example.Sample", header.className());
        assertEquals("Sample", header.simpleName());
        assertEquals("example", header.packageName());
        assertEquals("java/lang/Object", header.superName());
        assertEquals(List.of("example/Marker"), List.of(header.interfaces()));
        assertEquals("Sample.java", parsed.detail().sourceFile());
        assertEquals(3, header.annotations().length);
        assertTrue(Arrays.stream(header.annotations()).anyMatch(value ->
                value.name().equals("example.Info") && "class-value".equals(value.values().get("value"))));
        assertTrue(Arrays.stream(header.annotations()).anyMatch(value ->
                "VALUE".equals(value.member()) && "field-value".equals(value.values().get("value"))));
        assertTrue(Arrays.stream(header.annotations()).anyMatch(value ->
                ("greet(Ljava/lang/String;)Ljava/lang/String;").equals(value.member())
                        && "method-value".equals(value.values().get("value"))));

        assertEquals(2, parsed.members().size());
        Member value = parsed.members().stream().filter(member -> member.name().equals("VALUE")).findFirst().orElseThrow();
        assertFalse(value.method());
        assertTrue(value.isStatic());
        assertTrue(value.isPublic());
        assertEquals("constant", parsed.detail().members().get(value.key()).constantValue());

        Member greet = parsed.members().stream().filter(member -> member.name().equals("greet")).findFirst().orElseThrow();
        assertTrue(greet.method());
        assertEquals("(Ljava/lang/String;)Ljava/lang/String;", greet.descriptor());
        assertNotNull(parsed.detail().members().get(greet.key()));
    }
}
