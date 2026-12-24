package net.prominic.groovyls.classindex;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.objectweb.asm.ClassWriter;
import org.objectweb.asm.MethodVisitor;
import org.objectweb.asm.Opcodes;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class DirectoryClassSourceTest {

    @TempDir
    Path temp;

    @Test
    void enumeratesAndParsesDirectoryClasses() throws Exception {
        Path root = Files.createDirectories(temp.resolve("classes"));
        writeClass(root, "example/Alpha", "java/lang/Object", new String[0]);
        writeClass(root, "example/Beta", "example/Alpha", new String[0]);
        writeClass(root, "other/Alpha", "java/lang/Object", new String[0]);

        DirectoryClassSource source = new DirectoryClassSource(root);
        assertEquals(List.of("example", "other"), source.packages());
        assertEquals("example.Alpha", source.classInfo("example/Alpha").className());
        assertEquals("Alpha", source.classInfo("example/Alpha").simpleName());
        assertNull(source.classInfo("example/Missing"));
        assertEquals(List.of("example/Alpha", "example/Beta"), source.classesInPackage("example/").stream()
                .map(ClassHeader::internalName).toList());
        assertEquals(List.of("example/Alpha", "example/Beta"), source.classesWithPrefix("example/").stream()
                .map(ClassHeader::internalName).toList());
        assertEquals(List.of("example/Alpha", "other/Alpha"), source.classesBySimpleNamePrefix("Alpha").stream()
                .map(ClassHeader::internalName).toList());
        assertEquals(List.of("example/Alpha", "java/lang/Object"), source.supertypes("example/Beta"));
        assertTrue(source.membersOf("example/Alpha").stream().anyMatch(member -> member.name().equals("<init>")));
        assertNotNull(source.detailOf("example/Alpha"));
    }

    private static void writeClass(Path root, String name, String superName, String[] interfaces) throws Exception {
        ClassWriter writer = new ClassWriter(0);
        writer.visit(Opcodes.V25, Opcodes.ACC_PUBLIC | Opcodes.ACC_SUPER, name, null, superName, interfaces);
        MethodVisitor constructor = writer.visitMethod(Opcodes.ACC_PUBLIC, "<init>", "()V", null, null);
        constructor.visitCode();
        constructor.visitVarInsn(Opcodes.ALOAD, 0);
        constructor.visitMethodInsn(Opcodes.INVOKESPECIAL, superName, "<init>", "()V", false);
        constructor.visitInsn(Opcodes.RETURN);
        constructor.visitMaxs(1, 1);
        constructor.visitEnd();
        writer.visitEnd();
        Path file = root.resolve(name + ".class");
        Files.createDirectories(file.getParent());
        Files.write(file, writer.toByteArray());
    }
}
