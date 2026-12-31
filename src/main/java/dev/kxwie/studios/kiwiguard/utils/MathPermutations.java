package dev.kxwie.studios.kiwiguard.utils;

import org.objectweb.asm.Opcodes;
import org.objectweb.asm.tree.InsnList;
import org.objectweb.asm.tree.InsnNode;
import org.objectweb.asm.tree.LdcInsnNode;
import org.objectweb.asm.tree.VarInsnNode;

import java.util.Random;

public final class MathPermutations implements Opcodes {
    private MathPermutations() {}

    public static int modInverse32(int odd) {
        int inv = 1;
        for (int i = 0; i < 5; i++) {
            inv *= 2 - odd * inv;
        }
        return inv;
    }

    public static long modInverse64(long odd) {
        long inv = 1L;
        for (int i = 0; i < 6; i++) {
            inv *= 2L - odd * inv;
        }
        return inv;
    }

    public static long fnv1a64(String s) {
        long hash = 0xcbf29ce484222325L;
        for (int i = 0; i < s.length(); i++) {
            hash ^= s.charAt(i);
            hash *= 0x100000001b3L;
        }
        return hash;
    }

    public static long splitMix64(long z) {
        z = (z ^ (z >>> 30)) * 0xBF58476D1CE4E5B9L;
        z = (z ^ (z >>> 27)) * 0x94D049BB133111EBL;
        return z ^ (z >>> 31);
    }

    public static int splitMix32(long z) {
        long m = splitMix64(z);
        return (int) (m ^ (m >>> 32));
    }

    public record ArxMix64(long gamma, long m1, long m2, int s1, int s2, int s3, long saltA, long saltB) {
        public static ArxMix64 random(Random rng) {
            long gamma = randomOdd64(rng);
            long m1 = randomOdd64(rng);
            long m2 = randomOdd64(rng);
            long saltA = randomOdd64(rng);
            long saltB = randomOdd64(rng);
            int s1 = 25 + rng.nextInt(9);
            int s2 = 23 + rng.nextInt(9);
            int s3 = 27 + rng.nextInt(9);
            return new ArxMix64(gamma, m1, m2, s1, s2, s3, saltA, saltB);
        }

        private static long randomOdd64(Random rng) {
            long v;
            do {
                v = rng.nextLong() | 1L;
            } while (v == 1L || v == -1L
                    || v == 0x9E3779B97F4A7C15L
                    || v == 0xBF58476D1CE4E5B9L
                    || v == 0x94D049BB133111EBL);
            return v;
        }

        public long mix64(long z) {
            z = (z ^ (z >>> s1)) * m1;
            z = (z ^ (z >>> s2)) * m2;
            return z ^ (z >>> s3);
        }

        public int mix32(long z) {
            long m = mix64(z);
            return (int) (m ^ (m >>> 32));
        }

        public void emitMix64InPlace(InsnBuilder b, int zVar) {
            b._var(LLOAD, zVar)
                    ._var(LLOAD, zVar)
                    ._int(s1)
                    .lushr()
                    .lxor()
                    ._long(m1)
                    .lmul()
                    ._var(LSTORE, zVar)
                    ._var(LLOAD, zVar)
                    ._var(LLOAD, zVar)
                    ._int(s2)
                    .lushr()
                    .lxor()
                    ._long(m2)
                    .lmul()
                    ._var(LSTORE, zVar)
                    ._var(LLOAD, zVar)
                    ._var(LLOAD, zVar)
                    ._int(s3)
                    .lushr()
                    .lxor()
                    ._var(LSTORE, zVar);
        }
    }

    public record DisguisedTwinPoly32(int a0, int a1, int a2, int a3, int b0Blinded, int b1, int b2, int b3, int outK) {
        public static DisguisedTwinPoly32 random(Random rng) {
            int a0 = rng.nextInt();
            int a1 = rng.nextInt() | 1;
            if (a1 == 1 || a1 == -1) a1 = 0x3D1B7A29;
            int a2 = (rng.nextInt() & ~1) | 2;
            int a3 = (rng.nextInt() & ~3) | 4;
            int d = rng.nextInt() | 1;
            int d2 = d * d;
            int d3 = d2 * d;
            int b0 = a0 + a1 * d + a2 * d2 + a3 * d3;
            int b1 = a1 + 2 * a2 * d + 3 * a3 * d2;
            int b2 = a2 + 3 * a3 * d;
            int b3 = a3;
            int outK = rng.nextInt() | 1;
            return new DisguisedTwinPoly32(a0, a1, a2, a3, b0 + outK, b1, b2, b3, outK);
        }

        public int evalA(int x) {
            return ((a3 * x + a2) * x + a1) * x + a0;
        }

        public int evalB(int x) {
            int x2 = x * x;
            int x3 = x2 * x;
            return (b0Blinded + b1 * x + b2 * x2 + b3 * x3) - outK;
        }

        public void emitEvalA(InsnList list, int xSlot) {
            list.add(ASMUtils.pushInt(a3));
            list.add(new VarInsnNode(ILOAD, xSlot));
            list.add(new InsnNode(IMUL));
            list.add(ASMUtils.pushInt(a2));
            list.add(new InsnNode(IADD));
            list.add(new VarInsnNode(ILOAD, xSlot));
            list.add(new InsnNode(IMUL));
            list.add(ASMUtils.pushInt(a1));
            list.add(new InsnNode(IADD));
            list.add(new VarInsnNode(ILOAD, xSlot));
            list.add(new InsnNode(IMUL));
            list.add(ASMUtils.pushInt(a0));
            list.add(new InsnNode(IADD));
        }

        public void emitEvalB(InsnList list, int xSlot, int tmpSlot) {
            list.add(new VarInsnNode(ILOAD, xSlot));
            list.add(new VarInsnNode(ILOAD, xSlot));
            list.add(new InsnNode(IMUL));
            list.add(new VarInsnNode(ISTORE, tmpSlot));

            list.add(ASMUtils.pushInt(b0Blinded));
            list.add(new VarInsnNode(ILOAD, xSlot));
            list.add(ASMUtils.pushInt(b1));
            list.add(new InsnNode(IMUL));
            list.add(new InsnNode(IADD));
            list.add(new VarInsnNode(ILOAD, tmpSlot));
            list.add(ASMUtils.pushInt(b2));
            list.add(new InsnNode(IMUL));
            list.add(new InsnNode(IADD));
            list.add(new VarInsnNode(ILOAD, tmpSlot));
            list.add(new VarInsnNode(ILOAD, xSlot));
            list.add(new InsnNode(IMUL));
            list.add(ASMUtils.pushInt(b3));
            list.add(new InsnNode(IMUL));
            list.add(new InsnNode(IADD));
            list.add(ASMUtils.pushInt(outK));
            list.add(new InsnNode(ISUB));
        }
    }

    public record QuadPoly32(int a0, int a1, int a2, int a1Inv) {
        public static QuadPoly32 random(Random rng) {
            int a0 = rng.nextInt();
            int a1 = rng.nextInt() | 1;
            if (a1 == 1 || a1 == -1) a1 = 0x5BD1E995;
            int c = rng.nextInt() | 1;
            int a2 = c << 16;
            return new QuadPoly32(a0, a1, a2, modInverse32(a1));
        }

        public int eval(int x) {
            return a0 + a1 * x + a2 * x * x;
        }

        public int inverse(int y) {
            int d = y - a0;
            int u = d * a1Inv;
            int corr = a2 * u * u;
            return (d - corr) * a1Inv;
        }

        public void emitEval(InsnList list, int tmpSlot) {
            list.add(new VarInsnNode(ISTORE, tmpSlot));
            list.add(ASMUtils.pushInt(a0));
            list.add(new VarInsnNode(ILOAD, tmpSlot));
            list.add(ASMUtils.pushInt(a1));
            list.add(new InsnNode(IMUL));
            list.add(new InsnNode(IADD));
            list.add(new VarInsnNode(ILOAD, tmpSlot));
            list.add(new VarInsnNode(ILOAD, tmpSlot));
            list.add(new InsnNode(IMUL));
            list.add(ASMUtils.pushInt(a2));
            list.add(new InsnNode(IMUL));
            list.add(new InsnNode(IADD));
        }

        public void emitInverse(InsnList list, int dSlot, int uSlot) {
            list.add(ASMUtils.pushInt(a0));
            list.add(new InsnNode(ISUB));
            list.add(new InsnNode(DUP));
            list.add(new VarInsnNode(ISTORE, dSlot));
            list.add(ASMUtils.pushInt(a1Inv));
            list.add(new InsnNode(IMUL));
            list.add(new VarInsnNode(ISTORE, uSlot));
            list.add(new VarInsnNode(ILOAD, dSlot));
            list.add(new VarInsnNode(ILOAD, uSlot));
            list.add(new VarInsnNode(ILOAD, uSlot));
            list.add(new InsnNode(IMUL));
            list.add(ASMUtils.pushInt(a2));
            list.add(new InsnNode(IMUL));
            list.add(new InsnNode(ISUB));
            list.add(ASMUtils.pushInt(a1Inv));
            list.add(new InsnNode(IMUL));
        }

        public void emitInverseStackOnly(InsnList list) {
            list.add(ASMUtils.pushInt(a0));
            list.add(new InsnNode(ISUB));
            list.add(new InsnNode(DUP));
            list.add(ASMUtils.pushInt(a1Inv));
            list.add(new InsnNode(IMUL));
            list.add(new InsnNode(DUP));
            list.add(new InsnNode(IMUL));
            list.add(ASMUtils.pushInt(a2));
            list.add(new InsnNode(IMUL));
            list.add(new InsnNode(ISUB));
            list.add(ASMUtils.pushInt(a1Inv));
            list.add(new InsnNode(IMUL));
        }
    }

    public record QuadPoly64(long a0, long a1, long a2, long a1Inv) {
        public static QuadPoly64 random(Random rng) {
            long a0 = rng.nextLong();
            long a1 = rng.nextLong() | 1L;
            if (a1 == 1L || a1 == -1L) a1 = 0x6B43A9B5D27F1E3DL;
            long c = rng.nextLong() | 1L;
            long a2 = c << 32;
            return new QuadPoly64(a0, a1, a2, modInverse64(a1));
        }

        public long eval(long x) {
            return a0 + a1 * x + a2 * x * x;
        }

        public long inverse(long y) {
            long d = y - a0;
            long u = d * a1Inv;
            long corr = a2 * u * u;
            return (d - corr) * a1Inv;
        }

        public void emitEval(InsnList list, int tmpSlot) {
            list.add(new VarInsnNode(LSTORE, tmpSlot));
            list.add(new LdcInsnNode(a0));
            list.add(new VarInsnNode(LLOAD, tmpSlot));
            list.add(new LdcInsnNode(a1));
            list.add(new InsnNode(LMUL));
            list.add(new InsnNode(LADD));
            list.add(new VarInsnNode(LLOAD, tmpSlot));
            list.add(new VarInsnNode(LLOAD, tmpSlot));
            list.add(new InsnNode(LMUL));
            list.add(new LdcInsnNode(a2));
            list.add(new InsnNode(LMUL));
            list.add(new InsnNode(LADD));
        }

        public void emitInverse(InsnList list, int dSlot, int uSlot) {
            list.add(new LdcInsnNode(a0));
            list.add(new InsnNode(LSUB));
            list.add(new InsnNode(DUP2));
            list.add(new VarInsnNode(LSTORE, dSlot));
            list.add(new LdcInsnNode(a1Inv));
            list.add(new InsnNode(LMUL));
            list.add(new VarInsnNode(LSTORE, uSlot));
            list.add(new VarInsnNode(LLOAD, dSlot));
            list.add(new VarInsnNode(LLOAD, uSlot));
            list.add(new VarInsnNode(LLOAD, uSlot));
            list.add(new InsnNode(LMUL));
            list.add(new LdcInsnNode(a2));
            list.add(new InsnNode(LMUL));
            list.add(new InsnNode(LSUB));
            list.add(new LdcInsnNode(a1Inv));
            list.add(new InsnNode(LMUL));
        }
    }
}
