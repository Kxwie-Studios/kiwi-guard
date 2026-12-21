package dev.kxwie.studios.kiwiguard.polymorph.impl;

import dev.kxwie.studios.kiwiguard.polymorph.IntMask;
import dev.kxwie.studios.kiwiguard.utils.InsnBuilder;
import org.objectweb.asm.tree.InsnList;

public class LeftShiftMask extends IntMask<LeftShiftMask> {
    @Override
    public int apply(int num) {
        return num << value;
    }

    @Override
    public InsnList insns() {
        return new InsnBuilder()._int(value).ishl().result();
    }
}
