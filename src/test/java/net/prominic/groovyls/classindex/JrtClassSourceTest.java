package net.prominic.groovyls.classindex;

import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class JrtClassSourceTest {

    @Test
    void readsJdkClassesFromBootModules() {
        JrtClassSource source = new JrtClassSource();
        ClassHeader string = source.classInfo("java/lang/String");
        assertNotNull(string);
        assertEquals("java.lang.String", string.className());
        assertEquals("String", string.simpleName());
        assertEquals("java.lang", string.packageName());
        assertTrue(source.packages().contains("java.util"));
        assertTrue(source.classesWithPrefix("java/util/").stream()
                .anyMatch(header -> header.internalName().equals("java/util/List")));
        assertTrue(source.classesBySimpleNamePrefix("ArrayLi").stream()
                .anyMatch(header -> header.internalName().equals("java/util/ArrayList")));
        assertTrue(source.membersOf("java/lang/String").stream()
                .anyMatch(member -> member.name().equals("length") && member.method()));
        assertTrue(source.supertypes("java/util/ArrayList").contains("java/lang/Object"));
        assertFalse(source.classInfo("does/not/Exist") != null);
    }
}
