package com.cleanroommc.groovyscript.server.classindex;

import it.unimi.dsi.fastutil.ints.IntArrayList;
import net.minecraftforge.fml.common.discovery.asm.ASMModParser;
import net.minecraftforge.fml.common.discovery.cache.ClassScanRecord;
import net.minecraftforge.fml.common.discovery.cache.JarFingerprint;
import net.minecraftforge.fml.common.discovery.cache.JarScanRecord;
import net.minecraftforge.fml.common.discovery.cache.MemberFile;
import net.minecraftforge.fml.common.discovery.cache.MemberRecord;
import net.minecraftforge.fml.common.discovery.index.LoadIndex;
import net.prominic.groovyls.classindex.ClassHeader;
import net.prominic.groovyls.classindex.CompositeClassSource;
import net.prominic.groovyls.classindex.Member;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.objectweb.asm.ClassWriter;
import org.objectweb.asm.MethodVisitor;
import org.objectweb.asm.Opcodes;

import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;
import java.util.zip.ZipOutputStream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class LoaderClassSourceTest {

    @TempDir
    Path temp;

    @Test
    void resolvesClassesAndMembersInLoaderOrder() throws Exception {
        File gameDir = Files.createDirectories(temp.resolve("game")).toFile();
        File mods = Files.createDirectories(gameDir.toPath().resolve("mods")).toFile();
        File first = jar(mods, "first.jar", Map.of("pkg/Duplicate", clazz("pkg/Duplicate", "first")));
        File second = jar(mods, "second.jar", Map.of(
                "pkg/Duplicate", clazz("pkg/Duplicate", "second"),
                "pkg/OnlySecond", clazz("pkg/OnlySecond", "only")));

        LoadIndex index = new LoadIndex(gameDir, List.of(first, second));
        JarScanRecord firstScan = register(index, gameDir, first);
        JarScanRecord secondScan = register(index, gameDir, second);

        LoaderClassSource source = new LoaderClassSource(index);
        ClassHeader duplicate = source.classInfo("pkg/Duplicate");
        assertNotNull(duplicate);
        assertEquals("pkg.Duplicate", duplicate.className());
        assertNull(source.classInfo("pkg/Missing"));
        assertEquals(List.of("pkg/Duplicate", "pkg/OnlySecond"), source.allClasses().stream()
                .map(ClassHeader::internalName).toList());
        assertEquals(List.of("pkg"), source.packages());
        assertEquals(List.of("pkg/Duplicate", "pkg/OnlySecond"), source.classesInPackage("pkg/").stream()
                .map(ClassHeader::internalName).toList());
        assertEquals(List.of("pkg/Duplicate", "pkg/OnlySecond"), source.classesWithPrefix("pkg/").stream()
                .map(ClassHeader::internalName).toList());
        assertEquals(List.of("pkg/Duplicate"), source.classesBySimpleNamePrefix("Dup").stream()
                .map(ClassHeader::internalName).toList());
        assertTrue(source.membersOf("pkg/Duplicate").stream()
                .anyMatch(member -> member.name().equals("first")));
        assertTrue(source.membersOf("pkg/Duplicate").stream()
                .noneMatch(member -> member.name().equals("second")));
        assertEquals(List.of("java/lang/Object"), source.supertypes("pkg/Duplicate"));

        // Keep the scans reachable: registering them is what makes this a loader-index test rather than a cache test.
        assertEquals(1, firstScan.records().length);
        assertEquals(2, secondScan.records().length);
    }

    @Test
    void factoryIncludesArchivesOnBothSidesOfAClassDirectory() throws Exception {
        File gameDir = Files.createDirectories(temp.resolve("game")).toFile();
        File mods = Files.createDirectories(gameDir.toPath().resolve("mods")).toFile();
        File first = jar(mods, "first.jar", Map.of("pkg/First", clazz("pkg/First", "first")));
        File second = jar(mods, "second.jar", Map.of("pkg/Second", clazz("pkg/Second", "second")));
        File classes = Files.createDirectories(gameDir.toPath().resolve("classes")).toFile();
        Path directoryClass = classes.toPath().resolve("pkg/Directory.class");
        Files.createDirectories(directoryClass.getParent());
        Files.write(directoryClass, clazz("pkg/Directory", "directory"));

        LoadIndex index = new LoadIndex(gameDir, List.of(first, classes, second));
        register(index, gameDir, first);
        register(index, gameDir, second);

        CompositeClassSource source = ClassSourceFactory.fromLoadIndex(index);
        assertNotNull(source.classInfo("pkg/First"));
        assertNotNull(source.classInfo("pkg/Directory"));
        assertNotNull(source.classInfo("pkg/Second"));
        assertTrue(source.classesBySimpleNamePrefix("Directory").stream()
                .anyMatch(header -> header.className().equals("pkg.Directory")));
        assertTrue(source.classesBySimpleNamePrefix("First").stream()
                .anyMatch(header -> header.className().equals("pkg.First")));
        assertTrue(source.classesBySimpleNamePrefix("Second").stream()
                .anyMatch(header -> header.className().equals("pkg.Second")));
    }

    private static JarScanRecord register(LoadIndex index, File gameDir, File jar) throws IOException {
        List<ZipEntry> entries = new ArrayList<>();
        List<Integer> indices = new ArrayList<>();
        List<ClassScanRecord> records = new ArrayList<>();
        Map<String, MemberRecord[]> members = new LinkedHashMap<>();
        try (ZipFile zip = new ZipFile(jar)) {
            int ordinal = -1;
            for (ZipEntry entry : Collections.list(zip.entries())) {
                entries.add(entry);
                if (!entry.getName().endsWith(".class")) {
                    continue;
                }
                ordinal++;
                indices.add(ordinal);
                ASMModParser parser = new ASMModParser(zip.getInputStream(entry));
                records.add(parser.toRecord());
                members.put(parser.internalName(), parser.toMembers());
            }
        }
        IntArrayList ordinalIndices = new IntArrayList(indices);
        JarScanRecord scan = JarScanRecord.of(JarFingerprint.compute(entries), ordinalIndices, records);
        index.register(jar, scan);
        MemberFile.write(MemberFile.fileFor(gameDir, jar), scan.fingerprint(), members);
        return scan;
    }

    private static File jar(File dir, String name, Map<String, byte[]> classes) throws IOException {
        File file = new File(dir, name);
        try (ZipOutputStream out = new ZipOutputStream(Files.newOutputStream(file.toPath()))) {
            for (Map.Entry<String, byte[]> entry : classes.entrySet()) {
                out.putNextEntry(new ZipEntry(entry.getKey() + ".class"));
                out.write(entry.getValue());
                out.closeEntry();
            }
        }
        return file.getAbsoluteFile();
    }

    private static byte[] clazz(String name, String methodName) {
        ClassWriter writer = new ClassWriter(0);
        writer.visit(Opcodes.V25, Opcodes.ACC_PUBLIC | Opcodes.ACC_SUPER, name, null, "java/lang/Object", new String[0]);
        MethodVisitor constructor = writer.visitMethod(Opcodes.ACC_PUBLIC, "<init>", "()V", null, null);
        constructor.visitCode();
        constructor.visitVarInsn(Opcodes.ALOAD, 0);
        constructor.visitMethodInsn(Opcodes.INVOKESPECIAL, "java/lang/Object", "<init>", "()V", false);
        constructor.visitInsn(Opcodes.RETURN);
        constructor.visitMaxs(1, 1);
        constructor.visitEnd();
        MethodVisitor method = writer.visitMethod(Opcodes.ACC_PUBLIC, methodName, "()V", null, null);
        method.visitCode();
        method.visitInsn(Opcodes.RETURN);
        method.visitMaxs(0, 1);
        method.visitEnd();
        writer.visitEnd();
        return writer.toByteArray();
    }
}
