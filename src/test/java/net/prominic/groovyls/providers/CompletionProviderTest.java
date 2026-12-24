package net.prominic.groovyls.providers;

import net.prominic.groovyls.classindex.Member;
import org.junit.jupiter.api.Test;
import org.objectweb.asm.Opcodes;

import static org.junit.jupiter.api.Assertions.assertEquals;

class CompletionProviderTest {

    @Test
    void formatsMemberDescriptorsWithoutClassGraph() {
        Member method = new Member("sample", "(Ljava/lang/String;[I)I",
                Opcodes.ACC_PUBLIC | Opcodes.ACC_STATIC, true);
        assertEquals("sample(String, int[]) -> int", CompletionProvider.getDescriptor(method, true, true, true));
        assertEquals("sample(java.lang.String, int[])", CompletionProvider.getDescriptor(method, true, false, false));

        Member varargs = new Member("sample", "([Ljava/lang/String;)V",
                Opcodes.ACC_PUBLIC | Opcodes.ACC_STATIC | Opcodes.ACC_VARARGS, true);
        assertEquals("sample(String...)", CompletionProvider.getDescriptor(varargs, true, false, true));
    }
}
