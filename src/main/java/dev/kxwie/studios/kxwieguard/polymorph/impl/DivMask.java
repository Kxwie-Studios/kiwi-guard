package dev.kxwie.studios.kxwieguard.polymorph.impl;

import dev.kxwie.studios.kxwieguard.polymorph.IntMask;
import dev.kxwie.studios.kxwieguard.utils.InsnBuilder;
import org.objectweb.asm.tree.InsnList;

public class DivMask extends IntMask<DivMask> {
    @Override
    public DivMask ofValue(int value) {
        if (value == 0)
            throw new IllegalArgumentException("DivMask divisor must not be zero");
        return super.ofValue(value);
    }

    @Override
    public DivMask ofRandomValue() {
        int v;
        do {
            v = random.nextInt();
        } while (v == 0);
        return ofValue(v);
    }

    @Override
    public DivMask ofRandomValue(int min, int max) {
        if (min == 0 && max == 1)
            throw new IllegalArgumentException("DivMask range contains only zero");
        int v;
        do {
            v = random.nextInt(min, max);
        } while (v == 0);
        return ofValue(v);
    }

    @Override
    public DivMask ofRandomValue(int max) {
        if (max <= 1)
            return ofValue(1);
        int v;
        do {
            v = random.nextInt(max);
        } while (v == 0);
        return ofValue(v);
    }

    @Override
    public int apply(int num) {
        return num / value;
    }

    @Override
    public InsnList insns() {
        return new InsnBuilder()._int(value).idiv().result();
    }
}
