package dev.kxwie.studios.kiwiguard.classgen;

import dev.kxwie.studios.kiwiguard.context.Context;
import dev.kxwie.studios.kiwiguard.tree.impl.JClass;

public interface IClassGen {
    JClass create(Context context);
}
