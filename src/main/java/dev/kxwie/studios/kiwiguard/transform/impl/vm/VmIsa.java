package dev.kxwie.studios.kiwiguard.transform.impl.vm;

import dev.kxwie.studios.kiwiguard.utils.MathPermutations;

import java.util.HashSet;
import java.util.Random;

public final class VmIsa {
    public final int k1;
    public final int rkMul;
    public final int rkAdd;
    public final int rkRot;
    public final int bucketMask;
    public final int packMul;
    public final int clsSalt;
    public final int memSalt;
    public final long regMaskMul;
    public final long regMaskAdd;
    public final int imulBlindA;
    public final int imulBlindB;
    public final MathPermutations.ArxMix64 arxMix;
    public final long sboxMul;
    public final int sboxRot;
    public final int[] sboxS0 = new int[256];
    public final int[] sboxS1 = new int[256];
    public final int wbIa;
    public final int wbIb;
    public final int wbOmXor;
    public final int wbOmAnd;
    public final int wbOmOr;
    public final int wbOmAdd;
    public final int wbEm;
    public final int[] wbXor = new int[256];
    public final int[] wbAnd = new int[256];
    public final int[] wbOr = new int[256];
    public final int[] wbAdd = new int[512];

    public final int opPmov;
    public final int opRmov;
    public final int opLdi;
    public final int opLdl;
    public final int opLdNull;
    public final int opLdStr;
    public final int opLdCls;
    public final int opIinc;

    public final int[] opIadd;
    public final int[] opIsub;
    public final int[] opImul;
    public final int[] opIdiv;
    public final int[] opIrem;
    public final int[] opIxor;
    public final int[] opIand;
    public final int[] opIor;
    public final int[] opIshl;
    public final int[] opIshr;
    public final int[] opIushr;
    public final int[] opIneg;

    public final int[] opLadd;
    public final int[] opLsub;
    public final int[] opLmul;
    public final int[] opLdiv;
    public final int[] opLrem;
    public final int[] opLxor;
    public final int[] opLand;
    public final int[] opLor;
    public final int[] opLshl;
    public final int[] opLshr;
    public final int[] opLushr;
    public final int[] opLneg;
    public final int opLcmp;

    public final int opFusedIaddIxor;
    public final int opFusedImulIadd;
    public final int opFusedIxorIadd;

    public final int opConv;
    public final int opNewArr;
    public final int opANewArr;
    public final int opArrLen;
    public final int opPALoad;
    public final int opPAStore;
    public final int opAALoad;
    public final int opAAStore;

    public final int opRekey;
    public final int opJmp;
    public final int opBr1;
    public final int opBr2;
    public final int opBrNull;
    public final int opBrRef;
    public final int opSwitch;

    public final int opCast;
    public final int opInstOf;
    public final int opCall;
    public final int opRetV;
    public final int opRetP;
    public final int opRetR;
    public final int opThrow;

    public final int[] decoyOps;

    public VmIsa(Random rng) {
        int m1 = rng.nextInt() | 1;
        this.k1 = (m1 == 1 || m1 == -1) ? 0x3D1B7A29 : m1;
        int rm = rng.nextInt() | 1;
        this.rkMul = (rm == 1 || rm == -1) ? 0x71E39C45 : rm;
        this.rkAdd = rng.nextInt() | 1;
        this.rkRot = 5 + rng.nextInt(21);
        this.bucketMask = rng.nextInt() & 0xFFFF;
        int pm = rng.nextInt() | 1;
        this.packMul = (pm == 1 || pm == -1) ? 0x2F6E2B1 : pm;
        this.clsSalt = rng.nextInt();
        this.memSalt = rng.nextInt();
        long rmm = rng.nextLong() | 1L;
        this.regMaskMul = (rmm == 1L || rmm == -1L) ? 0x6A09E667F3BCC909L : rmm;
        this.regMaskAdd = rng.nextLong() | 1L;
        this.imulBlindA = rng.nextInt() | 1;
        this.imulBlindB = rng.nextInt() | 1;
        this.arxMix = MathPermutations.ArxMix64.random(rng);

        long sbm = rng.nextLong() | 1L;
        this.sboxMul = (sbm == 1L || sbm == -1L) ? 0x517CC1B727220A95L : sbm;
        this.sboxRot = 7 + rng.nextInt(45);
        int[] perm = new int[256];
        for (int i = 0; i < 256; i++) perm[i] = i;
        for (int i = 255; i > 0; i--) {
            int j = rng.nextInt(i + 1);
            int tmp = perm[i];
            perm[i] = perm[j];
            perm[j] = tmp;
        }
        for (int i = 0; i < 256; i++) {
            int m = rng.nextInt(256);
            this.sboxS0[i] = m;
            this.sboxS1[i] = perm[i] ^ m;
        }

        this.wbIa = rng.nextInt(16);
        this.wbIb = rng.nextInt(16);
        this.wbOmXor = rng.nextInt(16);
        this.wbOmAnd = rng.nextInt(16);
        this.wbOmOr = rng.nextInt(16);
        this.wbOmAdd = rng.nextInt(16);
        this.wbEm = rng.nextInt(256);
        for (int a = 0; a < 16; a++) {
            for (int b = 0; b < 16; b++) {
                int idx = ((a ^ this.wbIa) << 4) | (b ^ this.wbIb);
                this.wbXor[idx] = (((a ^ b) ^ this.wbOmXor) ^ this.wbEm) & 0xFF;
                this.wbAnd[idx] = (((a & b) ^ this.wbOmAnd) ^ this.wbEm) & 0xFF;
                this.wbOr[idx] = (((a | b) ^ this.wbOmOr) ^ this.wbEm) & 0xFF;
            }
        }
        for (int c = 0; c < 2; c++) {
            for (int a = 0; a < 16; a++) {
                for (int b = 0; b < 16; b++) {
                    int sum = a + b + c;
                    int nib = sum & 0xF;
                    int cout = (sum >>> 4) & 1;
                    int idx = ((c ^ (this.wbIa & 1)) << 8) | ((a ^ this.wbIa) << 4) | (b ^ this.wbIb);
                    this.wbAdd[idx] = (((cout << 4) | (nib ^ this.wbOmAdd)) ^ this.wbEm) & 0xFF;
                }
            }
        }

        var used = new HashSet<Integer>();
        this.opPmov = alloc(rng, used);
        this.opRmov = alloc(rng, used);
        this.opLdi = alloc(rng, used);
        this.opLdl = alloc(rng, used);
        this.opLdNull = alloc(rng, used);
        this.opLdStr = alloc(rng, used);
        this.opLdCls = alloc(rng, used);
        this.opIinc = alloc(rng, used);

        this.opIadd = allocN(rng, used, 3);
        this.opIsub = allocN(rng, used, 3);
        this.opImul = allocN(rng, used, 3);
        this.opIdiv = allocN(rng, used, 2);
        this.opIrem = allocN(rng, used, 2);
        this.opIxor = allocN(rng, used, 3);
        this.opIand = allocN(rng, used, 3);
        this.opIor = allocN(rng, used, 3);
        this.opIshl = allocN(rng, used, 3);
        this.opIshr = allocN(rng, used, 3);
        this.opIushr = allocN(rng, used, 3);
        this.opIneg = allocN(rng, used, 2);

        this.opLadd = allocN(rng, used, 3);
        this.opLsub = allocN(rng, used, 3);
        this.opLmul = allocN(rng, used, 3);
        this.opLdiv = allocN(rng, used, 2);
        this.opLrem = allocN(rng, used, 2);
        this.opLxor = allocN(rng, used, 3);
        this.opLand = allocN(rng, used, 2);
        this.opLor = allocN(rng, used, 2);
        this.opLshl = allocN(rng, used, 2);
        this.opLshr = allocN(rng, used, 2);
        this.opLushr = allocN(rng, used, 2);
        this.opLneg = allocN(rng, used, 2);
        this.opLcmp = alloc(rng, used);

        this.opFusedIaddIxor = alloc(rng, used);
        this.opFusedImulIadd = alloc(rng, used);
        this.opFusedIxorIadd = alloc(rng, used);

        this.opConv = alloc(rng, used);
        this.opNewArr = alloc(rng, used);
        this.opANewArr = alloc(rng, used);
        this.opArrLen = alloc(rng, used);
        this.opPALoad = alloc(rng, used);
        this.opPAStore = alloc(rng, used);
        this.opAALoad = alloc(rng, used);
        this.opAAStore = alloc(rng, used);

        this.opRekey = alloc(rng, used);
        this.opJmp = alloc(rng, used);
        this.opBr1 = alloc(rng, used);
        this.opBr2 = alloc(rng, used);
        this.opBrNull = alloc(rng, used);
        this.opBrRef = alloc(rng, used);
        this.opSwitch = alloc(rng, used);

        this.opCast = alloc(rng, used);
        this.opInstOf = alloc(rng, used);
        this.opCall = alloc(rng, used);
        this.opRetV = alloc(rng, used);
        this.opRetP = alloc(rng, used);
        this.opRetR = alloc(rng, used);
        this.opThrow = alloc(rng, used);

        this.decoyOps = allocN(rng, used, 8);
    }

    public boolean isAny(int op, int[] aliases) {
        for (int a : aliases) {
            if (a == op) return true;
        }
        return false;
    }

    public int stepRk(int rk, int word) {
        int x = rk ^ word;
        int rot = (x << rkRot) | (x >>> (32 - rkRot));
        return rot * rkMul + rkAdd;
    }

    public int pick(int[] aliases, Random rng) {
        return aliases[rng.nextInt(aliases.length)];
    }

    private static int alloc(Random rng, HashSet<Integer> used) {
        int v;
        do {
            v = 0x0100 + rng.nextInt(0xFE00);
        } while (!used.add(v));
        return v;
    }

    private static int[] allocN(Random rng, HashSet<Integer> used, int n) {
        int[] arr = new int[n];
        for (int i = 0; i < n; i++) {
            arr[i] = alloc(rng, used);
        }
        return arr;
    }
}
