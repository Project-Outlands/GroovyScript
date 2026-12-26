package net.prominic.groovyls.providers;

import net.prominic.groovyls.classindex.Member;
import org.codehaus.groovy.ast.ClassHelper;
import org.codehaus.groovy.ast.ClassNode;
import org.codehaus.groovy.ast.MethodNode;
import org.eclipse.lsp4j.CompletionItem;
import org.junit.jupiter.api.Test;
import org.objectweb.asm.Opcodes;

import static org.junit.jupiter.api.Assertions.assertEquals;

class CompletionProviderTest {

    @Test
    void sortsMembersDeclaredByTheRequestedClassFirst() {
        ClassNode itemStack = new ClassNode("net.minecraft.item.ItemStack", org.objectweb.asm.Opcodes.ACC_PUBLIC, ClassHelper.OBJECT_TYPE);
        ClassNode object = new ClassNode("java.lang.Object", org.objectweb.asm.Opcodes.ACC_PUBLIC, null);
        MethodNode inherited = new MethodNode("toString", org.objectweb.asm.Opcodes.ACC_PUBLIC, ClassHelper.VOID_TYPE, new org.codehaus.groovy.ast.Parameter[0], new ClassNode[0], null);
        inherited.setDeclaringClass(object);
        CompletionItem inheritedItem = new CompletionItem("toString");
        CompletionProvider.applyDeclaringClassSort(inheritedItem, inherited, itemStack);
        assertEquals("1toString", inheritedItem.getSortText());

        MethodNode declared = new MethodNode("copy", org.objectweb.asm.Opcodes.ACC_PUBLIC, ClassHelper.VOID_TYPE, new org.codehaus.groovy.ast.Parameter[0], new ClassNode[0], null);
        declared.setDeclaringClass(itemStack);
        CompletionItem declaredItem = new CompletionItem("copy");
        CompletionProvider.applyDeclaringClassSort(declaredItem, declared, itemStack);
        assertEquals("0copy", declaredItem.getSortText());
    }

    @Test
    void sortsExactClassNameMatchesFirst() {
        assertEquals("0ItemStack", CompletionProvider.classCompletionSortText("ItemStack", "ItemStack", false));
        assertEquals("1ItemStack", CompletionProvider.classCompletionSortText("ItemStack", "ItemSt", true));
        assertEquals("2ItemStack", CompletionProvider.classCompletionSortText("ItemStack", "ItemSt", false));
    }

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
