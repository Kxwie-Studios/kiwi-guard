package dev.kxwie.studios.kiwiguard.transform.impl.data.strings;

import dev.kxwie.studios.kiwiguard.context.Context;
import dev.kxwie.studios.kiwiguard.tree.impl.JClass;
import org.objectweb.asm.Opcodes;

import java.security.SecureRandom;
import java.util.List;

public interface IStringInitializer extends Opcodes {
    SecureRandom random = new SecureRandom();

    
    void generate(Context context, JClass clazz, String fieldName, String cacheName, List<String> strings);
}
