package net.prominic.groovyls.compiler.util;

import com.cleanroommc.groovyscript.sandbox.security.GroovySecurityManager;
import net.minecraft.launchwrapper.Launch;
import net.prominic.groovyls.classindex.Member;
import net.prominic.groovyls.compiler.ast.ASTContext;
import org.codehaus.groovy.ast.MethodNode;
import org.jetbrains.annotations.Nullable;
import org.objectweb.asm.Type;

import java.lang.reflect.Method;
import java.util.function.Function;

public class GroovyReflectionUtils {

    public static @Nullable Method resolveMethodFromMethodNode(MethodNode methodNode, ASTContext context) {
        for (Method m : methodNode.getDeclaringClass().getTypeClass().getMethods()) {
            if (!GroovySecurityManager.INSTANCE.isValid(m) || !methodNode.getName().equals(m.getName()) || methodNode.getParameters().length != m.getParameterCount()) {
                continue;
            }
            if (matchesParams(m.getParameterTypes(), methodNode.getParameters(), p -> p.getType().getTypeClass())) {
                return m;
            }
        }
        return null;
    }

    public static @Nullable Method resolveMethodFromMember(Member member, String ownerInternalName, ASTContext context) {
        try {
            Class<?> owner = Class.forName(ownerInternalName.replace('/', '.'), true, Launch.classLoader);
            Type[] argumentTypes = Type.getArgumentTypes(member.descriptor());
            Class<?>[] parameters = new Class<?>[argumentTypes.length];
            for (int i = 0; i < argumentTypes.length; i++) {
                parameters[i] = resolveType(argumentTypes[i]);
            }
            for (Method method : owner.getMethods()) {
                if (!GroovySecurityManager.INSTANCE.isValid(method) || !member.name().equals(method.getName())
                        || parameters.length != method.getParameterCount()) {
                    continue;
                }
                if (matchesParams(method.getParameterTypes(), parameters, java.util.function.Function.identity())) {
                    return method;
                }
            }
        } catch (ClassNotFoundException | LinkageError ignored) {
            // The index can describe a class the live class loader cannot load; it is not a usable completion.
        }
        return null;
    }

    private static Class<?> resolveType(Type type) throws ClassNotFoundException {
        return switch (type.getSort()) {
            case Type.BYTE -> byte.class;
            case Type.BOOLEAN -> boolean.class;
            case Type.CHAR -> char.class;
            case Type.SHORT -> short.class;
            case Type.INT -> int.class;
            case Type.FLOAT -> float.class;
            case Type.LONG -> long.class;
            case Type.DOUBLE -> double.class;
            case Type.VOID -> void.class;
            case Type.ARRAY -> Class.forName(type.getDescriptor().replace('/', '.'), false, Launch.classLoader);
            default -> Class.forName(type.getClassName(), true, Launch.classLoader);
        };
    }

    private static <T> boolean matchesParams(Class<?>[] params, T[] otherParams, Function<T, Class<?>> toClass) {
        for (int i = 0, n = params.length; i < n; i++) {
            if (!params[i].equals(toClass.apply(otherParams[i]))) return false;
        }
        return true;
    }
}
