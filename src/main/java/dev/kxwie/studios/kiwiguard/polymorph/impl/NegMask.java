package dev.kxwie.studios.kiwiguard.polymorph.impl;

import dev.kxwie.studios.kiwiguard.polymorph.IntMask;
import dev.kxwie.studios.kiwiguard.utils.InsnBuilder;
import org.objectweb.asm.tree.InsnList;

public class NegMask extends IntMask<NegMask> {
    @Override
    public int apply(int num) {
        return -num;
    }

    @Override
    public int applyInverse(int num) {
        return -num;
    }

    @Override
    public InsnList insns() {
        return new InsnBuilder().ineg().result();
    }
}
