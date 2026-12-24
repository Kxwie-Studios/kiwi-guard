package dev.kxwie.studios.kiwiguard.polymorph;

import dev.kxwie.studios.kiwiguard.polymorph.impl.*;
import org.objectweb.asm.tree.AbstractInsnNode;
import org.objectweb.asm.tree.InsnList;

import java.util.List;
import java.util.Stack;
import java.util.function.Supplier;


public class IntPolymorphStack extends Stack<IntMask<?>> {
    private static final List<Supplier<IntMask<?>>> allMasks = List.of(
            AddMask::new,
            SubMask::new,

            MulMask::new,
            DivMask::new,

            UShiftRightMask::new,
            RightShiftMask::new,
            LeftShiftMask::new,

            XorMask::new,
            OrMask::new,
            AndMask::new,

            NegMask::new
    );

    public static IntPolymorphStack of(IntMask<?>... masks) {
        var stack = new IntPolymorphStack();
        for(var mask : masks) {
            stack.push(mask);
        }

        return stack;
    }

    public int apply(int n) {
        for(var mask : this) {
            n = mask.apply(n);
        }

        return n;
    }

    public int applyInverse(int n) {
        for (int i = this.size() - 1; i >= 0; i--) {
            n = this.get(i).applyInverse(n);
        }

        return n;
    }

    public InsnList dump() {
        var ls = new InsnList();
        for(var mask : this) {
            ls.add(mask.insns());
        }

        return ls;
    }

    public InsnList dumpWithInsn(Supplier<AbstractInsnNode> between) {
        var ls = new InsnList();
        for(var mask : this) {
            ls.add(mask.insns());
            ls.add(between.get());
        }

        return ls;
    }

    public InsnList dumpWithList(Supplier<InsnList> between) {
        var ls = new InsnList();
        for(var mask : this) {
            ls.add(mask.insns());
            ls.add(between.get());
        }

        return ls;
    }
}
