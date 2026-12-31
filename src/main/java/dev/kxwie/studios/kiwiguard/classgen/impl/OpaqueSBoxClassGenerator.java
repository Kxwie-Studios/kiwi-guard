package dev.kxwie.studios.kiwiguard.classgen.impl;

import dev.kxwie.studios.kiwiguard.classgen.IClassGen;
import dev.kxwie.studios.kiwiguard.context.Context;
import dev.kxwie.studios.kiwiguard.property.Property;
import dev.kxwie.studios.kiwiguard.tree.impl.JClass;
import dev.kxwie.studios.kiwiguard.tree.impl.JField;
import dev.kxwie.studios.kiwiguard.tree.impl.JMethod;
import dev.kxwie.studios.kiwiguard.utils.InsnBuilder;
import org.objectweb.asm.Opcodes;
import org.objectweb.asm.Type;
import org.objectweb.asm.tree.LabelNode;
import org.objectweb.asm.tree.LdcInsnNode;

import java.nio.charset.StandardCharsets;
import java.util.Random;

public class OpaqueSBoxClassGenerator implements IClassGen, Opcodes {
    private final Random rng;

    public JClass helperClass;
    public JField s0Field;
    public JField s1Field;
    public JField s1Twin0Field;
    public JField s1Twin1Field;
    public JMethod spnA0;
    public JMethod spnB0;
    public JMethod spnA1;
    public JMethod spnB1;

    public OpaqueSBoxClassGenerator(Random rng) {
        this.rng = rng;
    }

    @Override
    public JClass create(Context context) {
        var clazz = context.createClass("java/lang/Object", ACC_PUBLIC | ACC_FINAL);
        clazz.properties().add(Property.SYNTHETIC_HELPER);
        clazz.properties().add(Property.VM_RUNTIME);
        clazz.properties().add(Property.ARRAY_ORACLE);
        this.helperClass = clazz;

        s0Field = clazz.createField(ACC_PRIVATE | ACC_STATIC | ACC_FINAL,
                context.dictionary().newFieldName(clazz, "[I"), "[I");
        s1Field = clazz.createField(ACC_PRIVATE | ACC_STATIC | ACC_FINAL,
                context.dictionary().newFieldName(clazz, "[I"), "[I");
        s1Twin0Field = clazz.createField(ACC_PRIVATE | ACC_STATIC | ACC_FINAL,
                context.dictionary().newFieldName(clazz, "[I"), "[I");
        s1Twin1Field = clazz.createField(ACC_PRIVATE | ACC_STATIC | ACC_FINAL,
                context.dictionary().newFieldName(clazz, "[I"), "[I");

        int[] perm = new int[256];
        for (int i = 0; i < 256; i++) {
            perm[i] = i;
        }
        for (int i = 255; i > 0; i--) {
            int j = rng.nextInt(i + 1);
            int t = perm[i];
            perm[i] = perm[j];
            perm[j] = t;
        }

        int delta0 = 1 + rng.nextInt(255);
        int delta1 = 1 + rng.nextInt(254);
        if (delta1 >= delta0) {
            delta1++;
        }

        int packKey = rng.nextInt();
        int packMul = randomOdd(rng);
        int prngSeed = rng.nextInt();
        int prngMul = randomOdd(rng);
        int prngAdd = randomOdd(rng);

        byte[] packed = new byte[256];
        for (int i = 0; i < 256; i++) {
            packed[i] = (byte) ((perm[i] ^ (packKey + i * packMul)) & 0xFF);
        }
        String packedStr = new String(packed, StandardCharsets.ISO_8859_1);

        var clinit = clazz.findOrCreateClinit();
        clinit.properties().add(Property.IGNORE_FLOW);
        clinit.properties().add(Property.IGNORE_MBA);
        clinit.properties().add(Property.IGNORE_INTEGER);

        int rawVar = clinit.allocVar();
        int tmpSVar = clinit.allocVar();
        int a0Var = clinit.allocVar();
        int a1Var = clinit.allocVar();
        int t0Var = clinit.allocVar();
        int t1Var = clinit.allocVar();
        int iVar = clinit.allocVar(Type.INT_TYPE);
        int stVar = clinit.allocVar(Type.INT_TYPE);

        var loop1 = new LabelNode();
        var done1 = new LabelNode();
        var loop2 = new LabelNode();
        var done2 = new LabelNode();

        var cb = new InsnBuilder()
                .label(new LabelNode())
                .add(context.properties().add(new LdcInsnNode(packedStr), Property.IGNORE_STRING))
                .field(GETSTATIC, "java/nio/charset/StandardCharsets", "ISO_8859_1", "Ljava/nio/charset/Charset;")
                .method(INVOKEVIRTUAL, "java/lang/String", "getBytes", "(Ljava/nio/charset/Charset;)[B")
                ._var(ASTORE, rawVar)
                ._int(256).newarray(T_INT)._var(ASTORE, tmpSVar)
                ._int(256).newarray(T_INT)._var(ASTORE, a0Var)
                ._int(256).newarray(T_INT)._var(ASTORE, a1Var)
                ._int(256).newarray(T_INT)._var(ASTORE, t0Var)
                ._int(256).newarray(T_INT)._var(ASTORE, t1Var)
                ._int(prngSeed)._var(ISTORE, stVar)
                ._int(0)._var(ISTORE, iVar)
                .label(loop1)
                ._var(ILOAD, iVar)._int(256).jump(IF_ICMPGE, done1)
                ._var(ALOAD, tmpSVar)._var(ILOAD, iVar)
                ._var(ALOAD, rawVar)._var(ILOAD, iVar).baload()
                ._int(packKey)._var(ILOAD, iVar)._int(packMul).imul().iadd()
                .ixor()._int(0xFF).iand()
                .iastore()
                ._var(ILOAD, stVar)._int(prngMul).imul()._int(prngAdd).iadd()._var(ISTORE, stVar)
                ._var(ALOAD, a0Var)._var(ILOAD, iVar)
                ._var(ILOAD, stVar)._var(ILOAD, stVar)._int(13).iushr().ixor()
                .iastore()
                .iinc(iVar, 1)
                ._goto(loop1)
                .label(done1)
                ._int(0)._var(ISTORE, iVar)
                .label(loop2)
                ._var(ILOAD, iVar)._int(256).jump(IF_ICMPGE, done2)
                ._var(ALOAD, a1Var)._var(ILOAD, iVar)
                ._var(ALOAD, a0Var)._var(ILOAD, iVar).iaload()
                ._var(ALOAD, tmpSVar)._var(ILOAD, iVar).iaload()
                .ixor().iastore()
                ._var(ALOAD, t0Var)._var(ILOAD, iVar)
                ._var(ALOAD, a0Var)._var(ILOAD, iVar).iaload()
                ._var(ALOAD, tmpSVar)._var(ILOAD, iVar)._int(delta0).ixor().iaload()
                .ixor().iastore()
                ._var(ALOAD, t1Var)._var(ILOAD, iVar)
                ._var(ALOAD, a0Var)._var(ILOAD, iVar).iaload()
                ._var(ALOAD, tmpSVar)._var(ILOAD, iVar)._int(delta1).ixor().iaload()
                .ixor().iastore()
                .iinc(iVar, 1)
                ._goto(loop2)
                .label(done2)
                ._var(ALOAD, a0Var).field(PUTSTATIC, clazz.name(), s0Field.name(), "[I")
                ._var(ALOAD, a1Var).field(PUTSTATIC, clazz.name(), s1Field.name(), "[I")
                ._var(ALOAD, t0Var).field(PUTSTATIC, clazz.name(), s1Twin0Field.name(), "[I")
                ._var(ALOAD, t1Var).field(PUTSTATIC, clazz.name(), s1Twin1Field.name(), "[I");

        clinit.insns().insert(cb.result());

        int m1a = randomOdd(rng);
        int sh1a = 11 + rng.nextInt(7);
        int k1a = rng.nextInt();
        int m2a = randomOdd(rng);
        int sh2a = 11 + rng.nextInt(7);
        int k2a = rng.nextInt();

        int m1b = randomOdd(rng);
        int sh1b = 11 + rng.nextInt(7);
        int k1b = rng.nextInt();
        int m2b = randomOdd(rng);
        int sh2b = 11 + rng.nextInt(7);
        int k2b = rng.nextInt();

        spnA0 = createSpnMethod(context, clazz, s1Field, s1Field, s1Field, s1Field, m1a, sh1a, k1a, m2a, sh2a, k2a);
        spnB0 = createSpnMethod(context, clazz, s1Twin0Field, s1Field, s1Field, s1Field, m1a, sh1a, k1a, m2a, sh2a, k2a);
        spnA1 = createSpnMethod(context, clazz, s1Field, s1Field, s1Field, s1Field, m1b, sh1b, k1b, m2b, sh2b, k2b);
        spnB1 = createSpnMethod(context, clazz, s1Field, s1Field, s1Twin1Field, s1Field, m1b, sh1b, k1b, m2b, sh2b, k2b);

        context.addArtificial(clazz);
        return clazz;
    }

    private JMethod createSpnMethod(
            Context context,
            JClass clazz,
            JField r1Lane0,
            JField r1Lane1,
            JField r1Lane2,
            JField r1Lane3,
            int m1, int sh1, int k1,
            int m2, int sh2, int k2
    ) {
        String name = context.dictionary().newMethodName(clazz, "(I)I");
        var method = clazz.createMethod(ACC_PUBLIC | ACC_STATIC, name, "(I)I");
        method.properties().add(Property.IGNORE_FLOW);
        method.properties().add(Property.IGNORE_MBA);
        method.properties().add(Property.IGNORE_INTEGER);

        int xVar = method.allocVar(Type.INT_TYPE);
        int yVar = method.allocVar(Type.INT_TYPE);

        var b = new InsnBuilder(method.insns()).label(new LabelNode());
        emitSubBytes(b, clazz.name(), xVar, r1Lane0, r1Lane1, r1Lane2, r1Lane3);
        b._int(m1).imul()._var(ISTORE, yVar)
                ._var(ILOAD, yVar)._var(ILOAD, yVar)._int(sh1).iushr().ixor()._int(k1).ixor()._var(ISTORE, yVar);
        emitSubBytes(b, clazz.name(), yVar, s1Field, s1Field, s1Field, s1Field);
        b._int(m2).imul()._var(ISTORE, yVar)
                ._var(ILOAD, yVar)._var(ILOAD, yVar)._int(sh2).iushr().ixor()._int(k2).ixor()
                ._ireturn();

        return method;
    }

    private void emitSubBytes(
            InsnBuilder b,
            String owner,
            int srcVar,
            JField lane0,
            JField lane1,
            JField lane2,
            JField lane3
    ) {
        emitSboxByte(b, owner, srcVar, 0, lane0);
        emitSboxByte(b, owner, srcVar, 8, lane1);
        b._int(8).ishl().ior();
        emitSboxByte(b, owner, srcVar, 16, lane2);
        b._int(16).ishl().ior();
        emitSboxByte(b, owner, srcVar, 24, lane3);
        b._int(24).ishl().ior();
    }

    private void emitSboxByte(InsnBuilder b, String owner, int srcVar, int shift, JField s1F) {
        b.field(GETSTATIC, owner, s0Field.name(), "[I")
                ._var(ILOAD, srcVar);
        if (shift > 0) {
            b._int(shift).iushr();
        }
        b._int(0xFF).iand().iaload()
                .field(GETSTATIC, owner, s1F.name(), "[I")
                ._var(ILOAD, srcVar);
        if (shift > 0) {
            b._int(shift).iushr();
        }
        b._int(0xFF).iand().iaload().ixor();
    }

    private static int randomOdd(Random rng) {
        int v;
        do {
            v = rng.nextInt() | 1;
        } while (v == 1 || v == -1);
        return v;
    }
}
