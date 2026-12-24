package net.prominic.groovyls.classindex;

import org.jetbrains.annotations.Nullable;
import org.junit.jupiter.api.Test;
import org.objectweb.asm.Opcodes;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

class CompositeClassSourceTest {

    @Test
    void firstSourceWinsAndSupertypesCrossSources() {
        ClassHeader duplicate = header("pkg/Duplicate", "java/lang/Object");
        ClassHeader child = header("pkg/Child", "pkg/Base");
        ClassHeader base = header("pkg/Base", "java/lang/Object");
        MapSource first = new MapSource(Map.of("pkg/Duplicate", duplicate, "pkg/Child", child));
        MapSource second = new MapSource(Map.of("pkg/Duplicate", header("pkg/Duplicate", "pkg/Other"), "pkg/Base", base));

        CompositeClassSource source = new CompositeClassSource(List.of(first, second));
        assertEquals("java/lang/Object", source.classInfo("pkg/Duplicate").superName());
        assertEquals(3, source.allClasses().size());
        assertEquals(List.of("pkg/Base", "java/lang/Object"), source.supertypes("pkg/Child"));
        assertEquals(Set.of("pkg/Duplicate", "pkg/Child", "pkg/Base"), source.classesWithPrefix("pkg/").stream()
                .map(ClassHeader::internalName).collect(java.util.stream.Collectors.toSet()));
        assertNull(source.classInfo("pkg/Missing"));
    }

    private static ClassHeader header(String name, String superName) {
        return new ClassHeader(name, Opcodes.V25, superName, Opcodes.ACC_PUBLIC, new String[0],
                new ClassHeader.Annotation[0]);
    }

    private static final class MapSource implements ClassSource {
        private final Map<String, ClassHeader> classes;

        private MapSource(Map<String, ClassHeader> classes) {
            this.classes = new LinkedHashMap<>(classes);
        }

        @Override
        public @Nullable ClassHeader classInfo(String internalName) {
            return classes.get(internalName);
        }

        @Override
        public List<ClassHeader> allClasses() {
            return List.copyOf(classes.values());
        }

        @Override
        public List<ClassHeader> classesInPackage(String packagePrefix) {
            return allClasses().stream().filter(header -> header.internalName().startsWith(packagePrefix)).toList();
        }

        @Override
        public List<ClassHeader> classesWithPrefix(String internalPrefix) {
            return allClasses().stream().filter(header -> header.internalName().startsWith(internalPrefix)).toList();
        }

        @Override
        public List<ClassHeader> classesBySimpleNamePrefix(String simpleNamePrefix) {
            return allClasses().stream().filter(header -> header.simpleName().startsWith(simpleNamePrefix)).toList();
        }

        @Override
        public List<String> packages() {
            return allClasses().stream().map(ClassHeader::packageName).distinct().toList();
        }

        @Override
        public List<Member> membersOf(String internalName) {
            return List.of();
        }

        @Override
        public ClassDetail detailOf(String internalName) {
            return ClassDetail.EMPTY;
        }

        @Override
        public List<String> supertypes(String internalName) {
            return List.of();
        }

        @Override
        public Optional<String> srgToMcp(String owner, String name, String descriptor) {
            return Optional.empty();
        }

        @Override
        public List<MemberRef> mcpToSrg(String owner, String mcpName, @Nullable String descriptor) {
            return List.of();
        }
    }
}
