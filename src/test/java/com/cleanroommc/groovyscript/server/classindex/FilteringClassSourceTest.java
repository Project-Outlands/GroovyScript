package com.cleanroommc.groovyscript.server.classindex;

import com.cleanroommc.groovyscript.api.GroovyBlacklist;
import com.cleanroommc.groovyscript.sandbox.security.GroovySecurityManager;
import net.prominic.groovyls.classindex.ClassDetail;
import net.prominic.groovyls.classindex.ClassHeader;
import net.prominic.groovyls.classindex.ClassSource;
import net.prominic.groovyls.classindex.Member;
import net.prominic.groovyls.classindex.MemberRef;
import org.jetbrains.annotations.Nullable;
import org.junit.jupiter.api.Test;
import org.objectweb.asm.Opcodes;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class FilteringClassSourceTest {

    @Test
    void appliesSandboxClassAndMemberRules() {
        ClassHeader system = header("java/lang/System", new ClassHeader.Annotation[0]);
        ClassHeader allowed = header("example/Allowed", new ClassHeader.Annotation[] {
                new ClassHeader.Annotation(GroovyBlacklist.class.getName(), "hidden()V", Map.of())
        });
        Map<String, ClassHeader> classes = new LinkedHashMap<>();
        classes.put("java/lang/Runtime", header("java/lang/Runtime", new ClassHeader.Annotation[0]));
        classes.put("java/lang/System", system);
        classes.put("com/sun/security/Internal", header("com/sun/security/Internal", new ClassHeader.Annotation[0]));
        classes.put("jdk/internal/Hidden", header("jdk/internal/Hidden", new ClassHeader.Annotation[0]));
        classes.put("codechicken/lib/CodeChickenLib", header("codechicken/lib/CodeChickenLib", new ClassHeader.Annotation[0]));
        classes.put("example/Allowed", allowed);
        Map<String, List<Member>> members = new LinkedHashMap<>();
        members.put("java/lang/System", List.of(
                new Member("exit", "(I)V", Opcodes.ACC_PUBLIC | Opcodes.ACC_STATIC, true),
                new Member("currentTimeMillis", "()J", Opcodes.ACC_PUBLIC | Opcodes.ACC_STATIC, true)));
        members.put("example/Allowed", List.of(
                new Member("hidden", "()V", Opcodes.ACC_PUBLIC, true),
                new Member("visible", "()V", Opcodes.ACC_PUBLIC, true)));

        FilteringClassSource source = new FilteringClassSource(new MapSource(classes, members),
                GroovySecurityManager.INSTANCE);
        assertNull(source.classInfo("java/lang/Runtime"));
        assertNull(source.classInfo("com/sun/security/Internal"));
        assertNull(source.classInfo("jdk/internal/Hidden"));
        assertTrue(source.allClasses().stream().noneMatch(header -> header.internalName().equals("java/lang/Runtime")));
        assertTrue(source.packages().stream().noneMatch(packageName -> packageName.startsWith("com.sun.")));
        assertTrue(source.packages().stream().noneMatch(packageName -> packageName.startsWith("jdk.")));
        assertTrue(source.packages().contains("codechicken.lib"));
        assertTrue(source.classesWithPrefix("codechicken/lib/CodeC").stream()
                .anyMatch(header -> header.className().equals("codechicken.lib.CodeChickenLib")));
        assertTrue(source.membersOf("java/lang/System").stream().noneMatch(member -> member.name().equals("exit")));
        assertTrue(source.membersOf("java/lang/System").stream().anyMatch(member -> member.name().equals("currentTimeMillis")));
        assertFalse(source.membersOf("example/Allowed").stream().anyMatch(member -> member.name().equals("hidden")));
        assertTrue(source.membersOf("example/Allowed").stream().anyMatch(member -> member.name().equals("visible")));
    }

    private static ClassHeader header(String name, ClassHeader.Annotation[] annotations) {
        return new ClassHeader(name, Opcodes.V25, "java/lang/Object", Opcodes.ACC_PUBLIC, new String[0], annotations);
    }

    private record MapSource(Map<String, ClassHeader> classes, Map<String, List<Member>> members) implements ClassSource {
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
            return members.getOrDefault(internalName, List.of());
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
