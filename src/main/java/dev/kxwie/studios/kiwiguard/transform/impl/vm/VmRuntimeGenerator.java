package dev.kxwie.studios.kiwiguard.transform.impl.vm;

import dev.kxwie.studios.kiwiguard.classgen.impl.StackFrameProbeClassGenerator;
import dev.kxwie.studios.kiwiguard.context.Context;
import dev.kxwie.studios.kiwiguard.property.Property;
import dev.kxwie.studios.kiwiguard.tree.impl.JClass;
import dev.kxwie.studios.kiwiguard.tree.impl.JField;
import dev.kxwie.studios.kiwiguard.tree.impl.JMethod;
import dev.kxwie.studios.kiwiguard.utils.InsnBuilder;
import dev.kxwie.studios.kiwiguard.utils.MathPermutations;
import dev.kxwie.studios.kiwiguard.utils.SwitchUtils;
import org.objectweb.asm.Opcodes;
import org.objectweb.asm.Type;
import org.objectweb.asm.tree.InsnNode;
import org.objectweb.asm.tree.LabelNode;
import org.objectweb.asm.tree.LdcInsnNode;
import org.objectweb.asm.tree.TryCatchBlockNode;

import java.nio.charset.StandardCharsets;
import java.util.*;

public final class VmRuntimeGenerator implements Opcodes {
    public static final String EXEC_DESC = "(Ljava/lang/invoke/MethodHandles$Lookup;II[J[Ljava/lang/Object;)Ljava/lang/Object;";

    private VmRuntimeGenerator() {}

    public record GeneratedVm(JClass vmClass, JMethod execMethod, JMethod rentPMethod, StackFrameProbeClassGenerator probeGen) {}

    public static GeneratedVm generate(
            Context context,
            VmIsa isa,
            VmCompiler.Pool pool,
            List<VmCompiler.CompiledMethod> methods,
            Random rng
    ) {
        var probeGen = new StackFrameProbeClassGenerator(rng);
        var probeClass = probeGen.create(context);

        var vm = context.createClass("java/lang/Object", ACC_PUBLIC | ACC_FINAL);
        vm.properties().add(Property.SYNTHETIC_HELPER);
        vm.properties().add(Property.VM_RUNTIME);
        vm.properties().add(Property.IGNORE_VIRTUALIZE);
        vm.properties().add(Property.IGNORE_ARRAY_SHIELD);

        var codeField = vm.createField(ACC_PRIVATE | ACC_STATIC | ACC_FINAL,
                context.dictionary().newFieldName(vm, "[[I"), "[[I");
        var initRkField = vm.createField(ACC_PRIVATE | ACC_STATIC | ACC_FINAL,
                context.dictionary().newFieldName(vm, "[I"), "[I");
        var strPoolField = vm.createField(ACC_PRIVATE | ACC_STATIC | ACC_FINAL,
                context.dictionary().newFieldName(vm, "[Ljava/lang/String;"), "[Ljava/lang/String;");
        var clsPoolField = vm.createField(ACC_PRIVATE | ACC_STATIC | ACC_FINAL,
                context.dictionary().newFieldName(vm, "[Ljava/lang/String;"), "[Ljava/lang/String;");
        var memPoolField = vm.createField(ACC_PRIVATE | ACC_STATIC | ACC_FINAL,
                context.dictionary().newFieldName(vm, "[Ljava/lang/String;"), "[Ljava/lang/String;");
        var mhCacheField = vm.createField(ACC_PRIVATE | ACC_STATIC | ACC_FINAL,
                context.dictionary().newFieldName(vm, "[Ljava/lang/invoke/MethodHandle;"), "[Ljava/lang/invoke/MethodHandle;");
        var mhTypeCacheField = vm.createField(ACC_PRIVATE | ACC_STATIC | ACC_FINAL,
                context.dictionary().newFieldName(vm, "[Ljava/lang/invoke/MethodType;"), "[Ljava/lang/invoke/MethodType;");
        var swField = vm.createField(ACC_PRIVATE | ACC_STATIC | ACC_FINAL,
                context.dictionary().newFieldName(vm, "[[I"), "[[I");
        var sboxS0Field = vm.createField(ACC_PRIVATE | ACC_STATIC | ACC_FINAL,
                context.dictionary().newFieldName(vm, "[I"), "[I");
        var sboxS1Field = vm.createField(ACC_PRIVATE | ACC_STATIC | ACC_FINAL,
                context.dictionary().newFieldName(vm, "[I"), "[I");
        var wbXorField = vm.createField(ACC_PRIVATE | ACC_STATIC | ACC_FINAL,
                context.dictionary().newFieldName(vm, "[I"), "[I");
        var wbAndField = vm.createField(ACC_PRIVATE | ACC_STATIC | ACC_FINAL,
                context.dictionary().newFieldName(vm, "[I"), "[I");
        var wbOrField = vm.createField(ACC_PRIVATE | ACC_STATIC | ACC_FINAL,
                context.dictionary().newFieldName(vm, "[I"), "[I");
        var wbAddField = vm.createField(ACC_PRIVATE | ACC_STATIC | ACC_FINAL,
                context.dictionary().newFieldName(vm, "[I"), "[I");
        var verifiedOwnerField = vm.createField(ACC_PRIVATE | ACC_STATIC | ACC_FINAL,
                context.dictionary().newFieldName(vm, "[Ljava/lang/Class;"), "[Ljava/lang/Class;");
        var verifiedHashField = vm.createField(ACC_PRIVATE | ACC_STATIC | ACC_FINAL,
                context.dictionary().newFieldName(vm, "[J"), "[J");
        var scratchTlField = vm.createField(ACC_PRIVATE | ACC_STATIC | ACC_FINAL,
                context.dictionary().newFieldName(vm, "Ljava/lang/ThreadLocal;"), "Ljava/lang/ThreadLocal;");
        var regCountField = vm.createField(ACC_PRIVATE | ACC_STATIC | ACC_FINAL,
                context.dictionary().newFieldName(vm, "[I"), "[I");

        long descKey = rng.nextLong();
        var decStrMethod = generateDecryptStr(context, vm, descKey, isa.arxMix);
        var unpackIntsMethod = generateUnpackInts(context, vm, isa.packMul);
        var sboxArxMethod = generateSboxArx64(context, vm, isa, sboxS0Field, sboxS1Field);
        var nextKeyMethod = generateNextRegKey(context, vm, isa, sboxArxMethod);
        var wbEncBin32Method = generateWbEncBin32(context, vm, isa);
        var wbEncAddSub32Method = generateWbEncAddSub32(context, vm, isa, wbAddField);
        var wbEncBlinded32Method = generateWbEncBlinded32(context, vm, isa, nextKeyMethod, wbXorField, wbAndField, wbOrField, wbAddField);
        var wbEncXor64Method = generateWbEncXor64(context, vm, isa, wbXorField);
        var wbEncAddSub64Method = generateWbEncAddSub64(context, vm, isa, wbAddField);
        var wbEncLongStepMethod = generateWbEncLongStep(context, vm, nextKeyMethod, wbEncXor64Method, wbEncAddSub64Method);
        var loadClsMethod = generateLoadClass(context, vm, clsPoolField, decStrMethod, isa.clsSalt);
        var invokeMemMethod = generateInvokeMember(context, vm, memPoolField, mhCacheField, mhTypeCacheField, decStrMethod, sboxArxMethod, isa);
        var newPrimArrMethod = generateNewPrimArr(context, vm);
        var newObjArrMethod = generateNewObjArr(context, vm, loadClsMethod);
        var primLoadMethod = generatePrimArrLoad(context, vm);
        var primStoreMethod = generatePrimArrStore(context, vm);
        var convMethod = generateConv(context, vm);
        var cmp1Method = generateCmp1(context, vm);
        var cmp2Method = generateCmp2(context, vm);
        var rethrowMethod = generateRethrow(context, vm);

        generateClinit(context, vm, isa, pool, methods, descKey, rng,
                codeField, initRkField, strPoolField, clsPoolField, memPoolField, mhCacheField, mhTypeCacheField, swField,
                sboxS0Field, sboxS1Field, wbXorField, wbAndField, wbOrField, wbAddField,
                verifiedOwnerField, verifiedHashField, scratchTlField, regCountField, unpackIntsMethod);

        var execMethod = generateExec(context, vm, isa, probeClass, probeGen.instanceField, probeGen.walkerField,
                codeField, initRkField, strPoolField, swField,
                wbXorField, wbAndField, wbOrField, verifiedOwnerField, verifiedHashField, scratchTlField, regCountField,
                decStrMethod, loadClsMethod, invokeMemMethod,
                newPrimArrMethod, newObjArrMethod, primLoadMethod, primStoreMethod,
                convMethod, cmp1Method, cmp2Method, rethrowMethod,
                sboxArxMethod, nextKeyMethod, wbEncBin32Method, wbEncAddSub32Method,
                wbEncBlinded32Method, wbEncLongStepMethod);
        var rentPMethod = generateRentP(vm, execMethod.name(), scratchTlField);

        for (var vmMethod : vm.methods()) {
            vmMethod.properties().add(Property.IGNORE_FLOW);
            vmMethod.properties().add(Property.IGNORE_MBA);
        }

        context.addArtificial(vm);
        return new GeneratedVm(vm, execMethod, rentPMethod, probeGen);
    }

    private static String encryptDesc(String s, long key, int salt, MathPermutations.ArxMix64 mix) {
        long st = key ^ ((long) salt * mix.gamma());
        var chars = s.toCharArray();
        for (int i = 0; i < chars.length; i++) {
            st += mix.gamma();
            long z = mix.mix64(st);
            chars[i] = (char) (chars[i] ^ ((int) z) ^ ((int) (z >>> 16)));
        }
        return new String(chars);
    }

    private static String packInts(int[] data, int key, int packMul) {
        var bytes = new byte[data.length * 4];
        for (int i = 0; i < data.length; i++) {
            int v = data[i] ^ (key + i * packMul);
            bytes[i * 4] = (byte) (v >>> 24);
            bytes[i * 4 + 1] = (byte) (v >>> 16);
            bytes[i * 4 + 2] = (byte) (v >>> 8);
            bytes[i * 4 + 3] = (byte) v;
        }
        return new String(bytes, StandardCharsets.ISO_8859_1);
    }

    private static void generateClinit(
            Context context,
            JClass vm,
            VmIsa isa,
            VmCompiler.Pool pool,
            List<VmCompiler.CompiledMethod> methods,
            long descKey,
            Random rng,
            JField codeField,
            JField initRkField,
            JField strPoolField,
            JField clsPoolField,
            JField memPoolField,
            JField mhCacheField,
            JField mhTypeCacheField,
            JField swField,
            JField sboxS0Field,
            JField sboxS1Field,
            JField wbXorField,
            JField wbAndField,
            JField wbOrField,
            JField wbAddField,
            JField verifiedOwnerField,
            JField verifiedHashField,
            JField scratchTlField,
            JField regCountField,
            JMethod unpackIntsMethod
    ) {
        var clinit = vm.findOrCreateClinit();
        var b = new InsnBuilder().label(new LabelNode());

        b.type(NEW, "java/lang/ThreadLocal").dup()
                .method(INVOKESPECIAL, "java/lang/ThreadLocal", "<init>", "()V")
                .field(PUTSTATIC, vm.name(), scratchTlField.name(), scratchTlField.desc());
        b._int(methods.size()).newarray(T_INT).field(PUTSTATIC, vm.name(), regCountField.name(), regCountField.desc());
        b._int(methods.size()).anewarray("java/lang/Class").field(PUTSTATIC, vm.name(), verifiedOwnerField.name(), verifiedOwnerField.desc());
        b._int(methods.size()).newarray(T_LONG).field(PUTSTATIC, vm.name(), verifiedHashField.name(), verifiedHashField.desc());
        b._int(methods.size()).anewarray("[I").field(PUTSTATIC, vm.name(), codeField.name(), codeField.desc());
        b._int(methods.size()).newarray(T_INT).field(PUTSTATIC, vm.name(), initRkField.name(), initRkField.desc());
        for (int i = 0; i < methods.size(); i++) {
            var cm = methods.get(i);
            b.field(GETSTATIC, vm.name(), regCountField.name(), regCountField.desc())
                    ._int(i)._int(cm.numRegs()).iastore();
            int packKey = rng.nextInt();
            b.field(GETSTATIC, vm.name(), codeField.name(), codeField.desc())
                    ._int(i)
                    .add(context.properties().add(new LdcInsnNode(packInts(cm.encryptedCode(), packKey, isa.packMul)), Property.IGNORE_STRING))
                    ._int(packKey)
                    .method(INVOKESTATIC, vm.name(), unpackIntsMethod.name(), unpackIntsMethod.desc())
                    .aastore();
            b.field(GETSTATIC, vm.name(), initRkField.name(), initRkField.desc())
                    ._int(i)
                    ._int(cm.initialRk())
                    .iastore();
        }

        b._int(pool.strings.size()).anewarray("java/lang/String").field(PUTSTATIC, vm.name(), strPoolField.name(), strPoolField.desc());
        for (int i = 0; i < pool.strings.size(); i++) {
            b.field(GETSTATIC, vm.name(), strPoolField.name(), strPoolField.desc())
                    ._int(i)
                    .add(context.properties().add(new LdcInsnNode(encryptDesc(pool.strings.get(i), descKey, i, isa.arxMix)), Property.IGNORE_STRING))
                    .aastore();
        }

        b._int(pool.classes.size()).anewarray("java/lang/String").field(PUTSTATIC, vm.name(), clsPoolField.name(), clsPoolField.desc());
        for (int i = 0; i < pool.classes.size(); i++) {
            b.field(GETSTATIC, vm.name(), clsPoolField.name(), clsPoolField.desc())
                    ._int(i)
                    .add(context.properties().add(new LdcInsnNode(encryptDesc(pool.classes.get(i), descKey, i ^ isa.clsSalt, isa.arxMix)), Property.IGNORE_STRING))
                    .aastore();
        }

        b._int(pool.members.size()).anewarray("java/lang/String").field(PUTSTATIC, vm.name(), memPoolField.name(), memPoolField.desc());
        b._int(pool.members.size()).anewarray("java/lang/invoke/MethodHandle").field(PUTSTATIC, vm.name(), mhCacheField.name(), mhCacheField.desc());
        b._int(pool.members.size()).anewarray("java/lang/invoke/MethodType").field(PUTSTATIC, vm.name(), mhTypeCacheField.name(), mhTypeCacheField.desc());
        for (int i = 0; i < pool.members.size(); i++) {
            var m = pool.members.get(i);
            var raw = m.kind() + "\u001F" + m.owner() + "\u001F" + m.name() + "\u001F" + m.desc();
            b.field(GETSTATIC, vm.name(), memPoolField.name(), memPoolField.desc())
                    ._int(i)
                    .add(context.properties().add(new LdcInsnNode(encryptDesc(raw, descKey, i ^ isa.memSalt, isa.arxMix)), Property.IGNORE_STRING))
                    .aastore();
        }

        b._int(pool.switches.size()).anewarray("[I").field(PUTSTATIC, vm.name(), swField.name(), swField.desc());
        for (int i = 0; i < pool.switches.size(); i++) {
            var sw = pool.switches.get(i);
            int[] packed = new int[2 + sw.keys().length * 3];
            packed[0] = sw.defaultPc();
            packed[1] = sw.defaultRk();
            for (int k = 0; k < sw.keys().length; k++) {
                packed[2 + k * 3] = sw.keys()[k];
                packed[2 + k * 3 + 1] = sw.targetPcs()[k];
                packed[2 + k * 3 + 2] = sw.targetRks()[k];
            }
            int packKey = rng.nextInt();
            b.field(GETSTATIC, vm.name(), swField.name(), swField.desc())
                    ._int(i)
                    .add(context.properties().add(new LdcInsnNode(packInts(packed, packKey, isa.packMul)), Property.IGNORE_STRING))
                    ._int(packKey)
                    .method(INVOKESTATIC, vm.name(), unpackIntsMethod.name(), unpackIntsMethod.desc())
                    .aastore();
        }

        emitPackedIntArrayField(b, context, vm, sboxS0Field, isa.sboxS0, isa.packMul, unpackIntsMethod, rng);
        emitPackedIntArrayField(b, context, vm, sboxS1Field, isa.sboxS1, isa.packMul, unpackIntsMethod, rng);
        emitPackedIntArrayField(b, context, vm, wbXorField, isa.wbXor, isa.packMul, unpackIntsMethod, rng);
        emitPackedIntArrayField(b, context, vm, wbAndField, isa.wbAnd, isa.packMul, unpackIntsMethod, rng);
        emitPackedIntArrayField(b, context, vm, wbOrField, isa.wbOr, isa.packMul, unpackIntsMethod, rng);
        emitPackedIntArrayField(b, context, vm, wbAddField, isa.wbAdd, isa.packMul, unpackIntsMethod, rng);

        clinit.insns().insert(b.result());
    }

    private static void emitPackedIntArrayField(
            InsnBuilder b,
            Context context,
            JClass vm,
            JField field,
            int[] data,
            int packMul,
            JMethod unpackIntsMethod,
            Random rng
    ) {
        int packKey = rng.nextInt();
        b.add(context.properties().add(new LdcInsnNode(packInts(data, packKey, packMul)), Property.IGNORE_STRING))
                ._int(packKey)
                .method(INVOKESTATIC, vm.name(), unpackIntsMethod.name(), unpackIntsMethod.desc())
                .field(PUTSTATIC, vm.name(), field.name(), field.desc());
    }

    private static JMethod generateSboxArx64(
            Context context, JClass vm, VmIsa isa, JField sboxS0Field, JField sboxS1Field
    ) {
        var desc = "(JJ)J";
        var m = vm.createMethod(ACC_PRIVATE | ACC_STATIC, context.dictionary().newMethodName(vm, desc), desc);
        int xVar = m.allocVar(Type.LONG_TYPE);
        int saltVar = m.allocVar(Type.LONG_TYPE);
        int vVar = m.allocVar(Type.LONG_TYPE);
        int i0Var = m.allocVar(Type.INT_TYPE);
        int i1Var = m.allocVar(Type.INT_TYPE);
        int s0Var = m.allocVar(Type.LONG_TYPE);
        int s1Var = m.allocVar(Type.LONG_TYPE);

        new InsnBuilder(m.insns())
                .label(new LabelNode())
                ._var(LLOAD, xVar)._var(LLOAD, saltVar).ladd()._long(isa.sboxMul).lmul()._var(LSTORE, vVar)
                ._var(LLOAD, vVar)
                ._var(LLOAD, vVar)._int(isa.sboxRot).lshl()
                ._var(LLOAD, vVar)._int(64 - isa.sboxRot).lushr()
                .lor().lxor()._var(LSTORE, vVar)
                ._var(LLOAD, vVar).l2i()._int(0xFF).iand()._var(ISTORE, i0Var)
                ._var(LLOAD, vVar)._int(24).lushr().l2i()._int(0xFF).iand()._var(ISTORE, i1Var)
                .field(GETSTATIC, vm.name(), sboxS0Field.name(), sboxS0Field.desc())._var(ILOAD, i0Var).iaload()
                .field(GETSTATIC, vm.name(), sboxS1Field.name(), sboxS1Field.desc())._var(ILOAD, i0Var).iaload()
                .ixor()._int(0xFF).iand().i2l()._var(LSTORE, s0Var)
                .field(GETSTATIC, vm.name(), sboxS0Field.name(), sboxS0Field.desc())._var(ILOAD, i1Var).iaload()
                .field(GETSTATIC, vm.name(), sboxS1Field.name(), sboxS1Field.desc())._var(ILOAD, i1Var).iaload()
                .ixor()._int(0xFF).iand().i2l()._var(LSTORE, s1Var)
                ._var(LLOAD, vVar)._var(LLOAD, vVar)._int(19).lushr().lxor()
                ._var(LLOAD, s0Var)._int(11).lshl().lxor()
                ._var(LLOAD, s1Var)._int(43).lshl().lxor()
                ._lreturn();
        return m;
    }

    private static JMethod generateNextRegKey(
            Context context, JClass vm, VmIsa isa, JMethod sboxArxMethod
    ) {
        var desc = "([J[II)J";
        var m = vm.createMethod(ACC_PRIVATE | ACC_STATIC, context.dictionary().newMethodName(vm, desc), desc);
        int saccVar = m.allocVar();
        int stateVar = m.allocVar();
        int slotVar = m.allocVar(Type.INT_TYPE);
        int saltVar = m.allocVar(Type.LONG_TYPE);
        int nxVar = m.allocVar(Type.LONG_TYPE);

        new InsnBuilder(m.insns())
                .label(new LabelNode())
                ._var(ALOAD, stateVar)._int(0).iaload().i2l()._int(32).lshl()
                ._var(ALOAD, stateVar)._int(1).iaload().i2l()._long(0xFFFFFFFFL).land().lxor()
                ._var(ILOAD, slotVar).i2l()._long(isa.regMaskMul).lmul().lxor()
                ._var(LSTORE, saltVar)
                ._var(ALOAD, saccVar)._int(0).laload()
                ._var(LLOAD, saltVar)
                .method(INVOKESTATIC, vm.name(), sboxArxMethod.name(), sboxArxMethod.desc())
                ._var(LSTORE, nxVar)
                ._var(ALOAD, saccVar)._int(0)._var(LLOAD, nxVar).lastore()
                ._var(LLOAD, nxVar)
                ._var(ALOAD, stateVar)._int(1).iaload().i2l()._int(17).lshl()
                .lxor()
                ._lreturn();
        return m;
    }

    private static JMethod generateWbEncBin32(Context context, JClass vm, VmIsa isa) {
        var desc = "([IIIIIII)I";
        var m = vm.createMethod(ACC_PRIVATE | ACC_STATIC, context.dictionary().newMethodName(vm, desc), desc);
        int tblVar = m.allocVar();
        int omVar = m.allocVar(Type.INT_TYPE);
        int eaVar = m.allocVar(Type.INT_TYPE);
        int kaVar = m.allocVar(Type.INT_TYPE);
        int ebVar = m.allocVar(Type.INT_TYPE);
        int kbVar = m.allocVar(Type.INT_TYPE);
        int knVar = m.allocVar(Type.INT_TYPE);
        int outVar = m.allocVar(Type.INT_TYPE);
        int shVar = m.allocVar(Type.INT_TYPE);
        int naVar = m.allocVar(Type.INT_TYPE);
        int nbVar = m.allocVar(Type.INT_TYPE);
        int moVar = m.allocVar(Type.INT_TYPE);

        var loop = new LabelNode();
        var done = new LabelNode();
        new InsnBuilder(m.insns())
                .label(new LabelNode())
                ._int(0)._var(ISTORE, outVar)
                ._int(0)._var(ISTORE, shVar)
                .label(loop)
                ._var(ILOAD, shVar)._int(32).jump(IF_ICMPGE, done)
                ._var(ILOAD, eaVar)._var(ILOAD, shVar).iushr()._int(0xF).iand()
                ._var(ILOAD, kaVar)._var(ILOAD, shVar).iushr()._int(0xF).iand()._int(isa.wbIa).ixor()
                .ixor()._var(ISTORE, naVar)
                ._var(ILOAD, ebVar)._var(ILOAD, shVar).iushr()._int(0xF).iand()
                ._var(ILOAD, kbVar)._var(ILOAD, shVar).iushr()._int(0xF).iand()._int(isa.wbIb).ixor()
                .ixor()._var(ISTORE, nbVar)
                ._var(ILOAD, knVar)._var(ILOAD, shVar).iushr()._int(0xF).iand()
                ._var(ILOAD, omVar).ixor()._int(isa.wbEm & 0xF).ixor()._var(ISTORE, moVar)
                ._var(ILOAD, outVar)
                ._var(ALOAD, tblVar)._var(ILOAD, naVar)._int(4).ishl()._var(ILOAD, nbVar).ior().iaload()
                ._var(ILOAD, moVar).ixor()._int(0xF).iand()._var(ILOAD, shVar).ishl()
                .ior()._var(ISTORE, outVar)
                .iinc(shVar, 4)
                ._goto(loop)
                .label(done)
                ._var(ILOAD, outVar)._ireturn();
        return m;
    }

    private static JMethod generateWbEncAddSub32(Context context, JClass vm, VmIsa isa, JField wbAddField) {
        var desc = "(IIIIII)I";
        var m = vm.createMethod(ACC_PRIVATE | ACC_STATIC, context.dictionary().newMethodName(vm, desc), desc);
        int eaVar = m.allocVar(Type.INT_TYPE);
        int kaVar = m.allocVar(Type.INT_TYPE);
        int ebVar = m.allocVar(Type.INT_TYPE);
        int kbVar = m.allocVar(Type.INT_TYPE);
        int knVar = m.allocVar(Type.INT_TYPE);
        int isSubVar = m.allocVar(Type.INT_TYPE);
        int cVar = m.allocVar(Type.INT_TYPE);
        int outVar = m.allocVar(Type.INT_TYPE);
        int shVar = m.allocVar(Type.INT_TYPE);
        int naVar = m.allocVar(Type.INT_TYPE);
        int nbVar = m.allocVar(Type.INT_TYPE);
        int tvVar = m.allocVar(Type.INT_TYPE);
        int moVar = m.allocVar(Type.INT_TYPE);

        var notSub = new LabelNode();
        var loop = new LabelNode();
        var done = new LabelNode();
        new InsnBuilder(m.insns())
                .label(new LabelNode())
                ._int(0)._var(ISTORE, cVar)
                ._var(ILOAD, isSubVar).jump(IFEQ, notSub)
                ._var(ILOAD, kbVar)._int(-1).ixor()._var(ISTORE, kbVar)
                ._int(1)._var(ISTORE, cVar)
                .label(notSub)
                ._int(0)._var(ISTORE, outVar)
                ._int(0)._var(ISTORE, shVar)
                .label(loop)
                ._var(ILOAD, shVar)._int(32).jump(IF_ICMPGE, done)
                ._var(ILOAD, eaVar)._var(ILOAD, shVar).iushr()._int(0xF).iand()
                ._var(ILOAD, kaVar)._var(ILOAD, shVar).iushr()._int(0xF).iand()._int(isa.wbIa).ixor()
                .ixor()._var(ISTORE, naVar)
                ._var(ILOAD, ebVar)._var(ILOAD, shVar).iushr()._int(0xF).iand()
                ._var(ILOAD, kbVar)._var(ILOAD, shVar).iushr()._int(0xF).iand()._int(isa.wbIb).ixor()
                .ixor()._var(ISTORE, nbVar)
                .field(GETSTATIC, vm.name(), wbAddField.name(), wbAddField.desc())
                ._var(ILOAD, cVar)._int(isa.wbIa & 1).ixor()._int(8).ishl()
                ._var(ILOAD, naVar)._int(4).ishl().ior()
                ._var(ILOAD, nbVar).ior()
                .iaload()._var(ISTORE, tvVar)
                ._var(ILOAD, knVar)._var(ILOAD, shVar).iushr()._int(0xF).iand()
                ._int(isa.wbOmAdd ^ (isa.wbEm & 0xF)).ixor()._var(ISTORE, moVar)
                ._var(ILOAD, tvVar)._int(isa.wbEm).ixor()._int(4).iushr()._int(1).iand()._var(ISTORE, cVar)
                ._var(ILOAD, outVar)
                ._var(ILOAD, tvVar)._var(ILOAD, moVar).ixor()._int(0xF).iand()._var(ILOAD, shVar).ishl()
                .ior()._var(ISTORE, outVar)
                .iinc(shVar, 4)
                ._goto(loop)
                .label(done)
                ._var(ILOAD, outVar)._ireturn();
        return m;
    }

    private static JMethod generateWbEncXor64(Context context, JClass vm, VmIsa isa, JField wbXorField) {
        var desc = "(JJJJJ)J";
        var m = vm.createMethod(ACC_PRIVATE | ACC_STATIC, context.dictionary().newMethodName(vm, desc), desc);
        int eaVar = m.allocVar(Type.LONG_TYPE);
        int kaVar = m.allocVar(Type.LONG_TYPE);
        int ebVar = m.allocVar(Type.LONG_TYPE);
        int kbVar = m.allocVar(Type.LONG_TYPE);
        int knVar = m.allocVar(Type.LONG_TYPE);
        int outVar = m.allocVar(Type.LONG_TYPE);
        int shVar = m.allocVar(Type.INT_TYPE);
        int naVar = m.allocVar(Type.INT_TYPE);
        int nbVar = m.allocVar(Type.INT_TYPE);
        int moVar = m.allocVar(Type.INT_TYPE);

        var loop = new LabelNode();
        var done = new LabelNode();
        new InsnBuilder(m.insns())
                .label(new LabelNode())
                ._long(0L)._var(LSTORE, outVar)
                ._int(0)._var(ISTORE, shVar)
                .label(loop)
                ._var(ILOAD, shVar)._int(64).jump(IF_ICMPGE, done)
                ._var(LLOAD, eaVar)._var(ILOAD, shVar).lushr().l2i()._int(0xF).iand()
                ._var(LLOAD, kaVar)._var(ILOAD, shVar).lushr().l2i()._int(0xF).iand()._int(isa.wbIa).ixor()
                .ixor()._var(ISTORE, naVar)
                ._var(LLOAD, ebVar)._var(ILOAD, shVar).lushr().l2i()._int(0xF).iand()
                ._var(LLOAD, kbVar)._var(ILOAD, shVar).lushr().l2i()._int(0xF).iand()._int(isa.wbIb).ixor()
                .ixor()._var(ISTORE, nbVar)
                ._var(LLOAD, knVar)._var(ILOAD, shVar).lushr().l2i()._int(0xF).iand()
                ._int(isa.wbOmXor ^ (isa.wbEm & 0xF)).ixor()._var(ISTORE, moVar)
                ._var(LLOAD, outVar)
                .field(GETSTATIC, vm.name(), wbXorField.name(), wbXorField.desc())
                ._var(ILOAD, naVar)._int(4).ishl()._var(ILOAD, nbVar).ior().iaload()
                ._var(ILOAD, moVar).ixor()._int(0xF).iand().i2l()._var(ILOAD, shVar).lshl()
                .lor()._var(LSTORE, outVar)
                .iinc(shVar, 4)
                ._goto(loop)
                .label(done)
                ._var(LLOAD, outVar)._lreturn();
        return m;
    }

    private static JMethod generateWbEncAddSub64(Context context, JClass vm, VmIsa isa, JField wbAddField) {
        var desc = "(JJJJJI)J";
        var m = vm.createMethod(ACC_PRIVATE | ACC_STATIC, context.dictionary().newMethodName(vm, desc), desc);
        int eaVar = m.allocVar(Type.LONG_TYPE);
        int kaVar = m.allocVar(Type.LONG_TYPE);
        int ebVar = m.allocVar(Type.LONG_TYPE);
        int kbVar = m.allocVar(Type.LONG_TYPE);
        int knVar = m.allocVar(Type.LONG_TYPE);
        int isSubVar = m.allocVar(Type.INT_TYPE);
        int cVar = m.allocVar(Type.INT_TYPE);
        int outVar = m.allocVar(Type.LONG_TYPE);
        int shVar = m.allocVar(Type.INT_TYPE);
        int naVar = m.allocVar(Type.INT_TYPE);
        int nbVar = m.allocVar(Type.INT_TYPE);
        int tvVar = m.allocVar(Type.INT_TYPE);
        int moVar = m.allocVar(Type.INT_TYPE);

        var notSub = new LabelNode();
        var loop = new LabelNode();
        var done = new LabelNode();
        new InsnBuilder(m.insns())
                .label(new LabelNode())
                ._int(0)._var(ISTORE, cVar)
                ._var(ILOAD, isSubVar).jump(IFEQ, notSub)
                ._var(LLOAD, kbVar)._long(-1L).lxor()._var(LSTORE, kbVar)
                ._int(1)._var(ISTORE, cVar)
                .label(notSub)
                ._long(0L)._var(LSTORE, outVar)
                ._int(0)._var(ISTORE, shVar)
                .label(loop)
                ._var(ILOAD, shVar)._int(64).jump(IF_ICMPGE, done)
                ._var(LLOAD, eaVar)._var(ILOAD, shVar).lushr().l2i()._int(0xF).iand()
                ._var(LLOAD, kaVar)._var(ILOAD, shVar).lushr().l2i()._int(0xF).iand()._int(isa.wbIa).ixor()
                .ixor()._var(ISTORE, naVar)
                ._var(LLOAD, ebVar)._var(ILOAD, shVar).lushr().l2i()._int(0xF).iand()
                ._var(LLOAD, kbVar)._var(ILOAD, shVar).lushr().l2i()._int(0xF).iand()._int(isa.wbIb).ixor()
                .ixor()._var(ISTORE, nbVar)
                .field(GETSTATIC, vm.name(), wbAddField.name(), wbAddField.desc())
                ._var(ILOAD, cVar)._int(isa.wbIa & 1).ixor()._int(8).ishl()
                ._var(ILOAD, naVar)._int(4).ishl().ior()
                ._var(ILOAD, nbVar).ior()
                .iaload()._var(ISTORE, tvVar)
                ._var(LLOAD, knVar)._var(ILOAD, shVar).lushr().l2i()._int(0xF).iand()
                ._int(isa.wbOmAdd ^ (isa.wbEm & 0xF)).ixor()._var(ISTORE, moVar)
                ._var(ILOAD, tvVar)._int(isa.wbEm).ixor()._int(4).iushr()._int(1).iand()._var(ISTORE, cVar)
                ._var(LLOAD, outVar)
                ._var(ILOAD, tvVar)._var(ILOAD, moVar).ixor()._int(0xF).iand().i2l()._var(ILOAD, shVar).lshl()
                .lor()._var(LSTORE, outVar)
                .iinc(shVar, 4)
                ._goto(loop)
                .label(done)
                ._var(LLOAD, outVar)._lreturn();
        return m;
    }

    private static JMethod generateWbEncBlinded32(
            Context context,
            JClass vm,
            VmIsa isa,
            JMethod nextKeyMethod,
            JField wbXorField,
            JField wbAndField,
            JField wbOrField,
            JField wbAddField
    ) {
        var desc = "([J[I[J[JIIII)V";
        var m = vm.createMethod(ACC_PRIVATE | ACC_STATIC, context.dictionary().newMethodName(vm, desc), desc);
        int saccBoxVar = m.allocVar();
        int stateVar = m.allocVar();
        int pVar = m.allocVar();
        int mVar = m.allocVar();
        int a0 = m.allocVar(Type.INT_TYPE);
        int a1 = m.allocVar(Type.INT_TYPE);
        int a2 = m.allocVar(Type.INT_TYPE);
        int modeVar = m.allocVar(Type.INT_TYPE);
        int uVar = m.allocVar(Type.INT_TYPE);
        int vVar = m.allocVar(Type.INT_TYPE);
        int bVar = m.allocVar(Type.INT_TYPE);
        int kmVar = m.allocVar(Type.INT_TYPE);
        int emVar = m.allocVar(Type.INT_TYPE);
        int nkVar = m.allocVar(Type.LONG_TYPE);

        var lAdd = new LabelNode();
        var lSub = new LabelNode();
        var lXor = new LabelNode();
        var lAnd = new LabelNode();
        var lOr = new LabelNode();
        var lStore = new LabelNode();

        var b = new InsnBuilder(m.insns())
                .label(new LabelNode())
                ._var(ALOAD, pVar)._var(ILOAD, a1).laload().l2i()
                ._var(ALOAD, mVar)._var(ILOAD, a1).laload().l2i().ixor()._var(ISTORE, uVar)
                ._var(ALOAD, pVar)._var(ILOAD, a2).laload().l2i()
                ._var(ALOAD, mVar)._var(ILOAD, a2).laload().l2i().ixor()._var(ISTORE, vVar)
                ._var(ALOAD, saccBoxVar)._var(ALOAD, stateVar)._var(ILOAD, a0)._var(ILOAD, modeVar).ixor()
                .method(INVOKESTATIC, vm.name(), nextKeyMethod.name(), nextKeyMethod.desc())
                ._var(LSTORE, nkVar)
                ._var(LLOAD, nkVar).l2i()._var(ISTORE, kmVar)
                .field(GETSTATIC, vm.name(), wbAddField.name(), wbAddField.desc())
                ._var(ILOAD, uVar)._var(ILOAD, vVar).ixor()._int(511).iand().iaload()
                ._var(ISTORE, bVar)
                ._var(ILOAD, modeVar)
                .tableswitch(lAdd, 0, 4, new LabelNode[]{lAdd, lSub, lXor, lAnd, lOr})
                .label(lAdd)
                ._var(ILOAD, uVar)._var(ILOAD, vVar).iadd()._var(ILOAD, bVar).ixor()
                ._var(ILOAD, kmVar)._var(ILOAD, bVar).ixor().ixor()
                ._goto(lStore)
                .label(lSub)
                ._var(ILOAD, uVar)._var(ILOAD, vVar).isub()._var(ILOAD, bVar).ixor()
                ._var(ILOAD, kmVar)._var(ILOAD, bVar).ixor().ixor()
                ._goto(lStore)
                .label(lXor)
                ._var(ILOAD, uVar)._var(ILOAD, vVar).ixor()
                .field(GETSTATIC, vm.name(), wbXorField.name(), wbXorField.desc())
                ._var(ILOAD, kmVar)._int(255).iand().iaload().dup()._var(ISTORE, bVar).ixor()
                ._var(ILOAD, kmVar)._var(ILOAD, bVar).ixor().ixor()
                ._goto(lStore)
                .label(lAnd)
                ._var(ILOAD, uVar)._var(ILOAD, vVar).iand()
                .field(GETSTATIC, vm.name(), wbAndField.name(), wbAndField.desc())
                ._var(ILOAD, kmVar)._int(255).iand().iaload().dup()._var(ISTORE, bVar).ixor()
                ._var(ILOAD, kmVar)._var(ILOAD, bVar).ixor().ixor()
                ._goto(lStore)
                .label(lOr)
                ._var(ILOAD, uVar)._var(ILOAD, vVar).ior()
                .field(GETSTATIC, vm.name(), wbOrField.name(), wbOrField.desc())
                ._var(ILOAD, kmVar)._int(255).iand().iaload().dup()._var(ISTORE, bVar).ixor()
                ._var(ILOAD, kmVar)._var(ILOAD, bVar).ixor().ixor()
                .label(lStore)
                ._var(ISTORE, emVar);
        emitEncodedStoreIntRaw(b, pVar, mVar, a0, emVar, nkVar);
        b._return();
        return m;
    }

    private static JMethod generateWbEncLongStep(
            Context context,
            JClass vm,
            JMethod nextKeyMethod,
            JMethod wbEncXor64Method,
            JMethod wbEncAddSub64Method
    ) {
        var desc = "([J[I[J[JIIIII)V";
        var m = vm.createMethod(ACC_PRIVATE | ACC_STATIC, context.dictionary().newMethodName(vm, desc), desc);
        int saccBoxVar = m.allocVar();
        int stateVar = m.allocVar();
        int pVar = m.allocVar();
        int mVar = m.allocVar();
        int a0 = m.allocVar(Type.INT_TYPE);
        int first = m.allocVar(Type.INT_TYPE);
        int second = m.allocVar(Type.INT_TYPE);
        int saltVar = m.allocVar(Type.INT_TYPE);
        int modeVar = m.allocVar(Type.INT_TYPE);
        int nkVar = m.allocVar(Type.LONG_TYPE);
        int erVar = m.allocVar(Type.LONG_TYPE);

        var lXor = new LabelNode();
        var lDone = new LabelNode();
        new InsnBuilder(m.insns())
                .label(new LabelNode())
                ._var(ALOAD, saccBoxVar)._var(ALOAD, stateVar)._var(ILOAD, a0)._var(ILOAD, saltVar).ixor()
                .method(INVOKESTATIC, vm.name(), nextKeyMethod.name(), nextKeyMethod.desc())
                ._var(LSTORE, nkVar)
                ._var(ALOAD, pVar)._var(ILOAD, first).laload()
                ._var(ALOAD, mVar)._var(ILOAD, first).laload()
                ._var(ALOAD, pVar)._var(ILOAD, second).laload()
                ._var(ALOAD, mVar)._var(ILOAD, second).laload()
                ._var(LLOAD, nkVar)
                ._var(ILOAD, modeVar)._int(2).jump(IF_ICMPEQ, lXor)
                ._var(ILOAD, modeVar)
                .method(INVOKESTATIC, vm.name(), wbEncAddSub64Method.name(), wbEncAddSub64Method.desc())
                ._goto(lDone)
                .label(lXor)
                .method(INVOKESTATIC, vm.name(), wbEncXor64Method.name(), wbEncXor64Method.desc())
                .label(lDone)
                ._var(LSTORE, erVar)
                ._var(ALOAD, mVar)._var(ILOAD, a0)._var(LLOAD, nkVar).lastore()
                ._var(ALOAD, pVar)._var(ILOAD, a0)._var(LLOAD, erVar).lastore()
                ._return();
        return m;
    }

    private static JMethod generateDecryptStr(Context context, JClass vm, long descKey, MathPermutations.ArxMix64 mix) {
        var desc = "(Ljava/lang/String;I)Ljava/lang/String;";
        var m = vm.createMethod(ACC_PRIVATE | ACC_STATIC, context.dictionary().newMethodName(vm, desc), desc);
        int sVar = m.allocVar();
        int saltVar = m.allocVar(Type.INT_TYPE);
        int stVar = m.allocVar(Type.LONG_TYPE);
        int zVar = m.allocVar(Type.LONG_TYPE);
        int arrVar = m.allocVar();
        int iVar = m.allocVar(Type.INT_TYPE);

        var loop = new LabelNode();
        var done = new LabelNode();
        var b = new InsnBuilder(m.insns())
                .label(new LabelNode())
                ._long(descKey)
                ._var(ILOAD, saltVar)
                .i2l()
                ._long(mix.gamma())
                .lmul()
                .lxor()
                ._var(LSTORE, stVar)
                ._var(ALOAD, sVar)
                .method(INVOKEVIRTUAL, "java/lang/String", "toCharArray", "()[C")
                ._var(ASTORE, arrVar)
                ._int(0)
                ._var(ISTORE, iVar)
                .label(loop)
                ._var(ILOAD, iVar)
                ._var(ALOAD, arrVar)
                .arraylength()
                .jump(IF_ICMPGE, done)
                ._var(LLOAD, stVar)
                ._long(mix.gamma())
                .ladd()
                .dup2()
                ._var(LSTORE, stVar)
                ._var(LSTORE, zVar);
        mix.emitMix64InPlace(b, zVar);
        b._var(ALOAD, arrVar)
                ._var(ILOAD, iVar)
                .dup2()
                .caload()
                ._var(LLOAD, zVar)
                .l2i()
                .ixor()
                ._var(LLOAD, zVar)
                ._int(16)
                .lushr()
                .l2i()
                .ixor()
                .i2c()
                .castore()
                .iinc(iVar, 1)
                ._goto(loop)
                .label(done)
                .type(NEW, "java/lang/String")
                .dup()
                ._var(ALOAD, arrVar)
                .method(INVOKESPECIAL, "java/lang/String", "<init>", "([C)V")
                ._areturn();
        return m;
    }

    private static JMethod generateUnpackInts(Context context, JClass vm, int packMul) {
        var desc = "(Ljava/lang/String;I)[I";
        var m = vm.createMethod(ACC_PRIVATE | ACC_STATIC, context.dictionary().newMethodName(vm, desc), desc);
        int sVar = m.allocVar();
        int kVar = m.allocVar(Type.INT_TYPE);
        int bytesVar = m.allocVar();
        int lenVar = m.allocVar(Type.INT_TYPE);
        int outVar = m.allocVar();
        int iVar = m.allocVar(Type.INT_TYPE);
        int bVar = m.allocVar(Type.INT_TYPE);

        var loop = new LabelNode();
        var done = new LabelNode();
        new InsnBuilder(m.insns())
                .label(new LabelNode())
                ._var(ALOAD, sVar)
                .field(GETSTATIC, "java/nio/charset/StandardCharsets", "ISO_8859_1", "Ljava/nio/charset/Charset;")
                .method(INVOKEVIRTUAL, "java/lang/String", "getBytes", "(Ljava/nio/charset/Charset;)[B")
                ._var(ASTORE, bytesVar)
                ._var(ALOAD, bytesVar)
                .arraylength()
                ._int(2)
                .iushr()
                ._var(ISTORE, lenVar)
                ._var(ILOAD, lenVar)
                .newarray(T_INT)
                ._var(ASTORE, outVar)
                ._int(0)
                ._var(ISTORE, iVar)
                .label(loop)
                ._var(ILOAD, iVar)
                ._var(ILOAD, lenVar)
                .jump(IF_ICMPGE, done)
                ._var(ILOAD, iVar)
                ._int(2)
                .ishl()
                ._var(ISTORE, bVar)
                ._var(ALOAD, outVar)
                ._var(ILOAD, iVar)
                ._var(ALOAD, bytesVar)
                ._var(ILOAD, bVar)
                .baload()
                ._int(0xFF)
                .iand()
                ._int(24)
                .ishl()
                ._var(ALOAD, bytesVar)
                ._var(ILOAD, bVar)
                ._int(1)
                .iadd()
                .baload()
                ._int(0xFF)
                .iand()
                ._int(16)
                .ishl()
                .ior()
                ._var(ALOAD, bytesVar)
                ._var(ILOAD, bVar)
                ._int(2)
                .iadd()
                .baload()
                ._int(0xFF)
                .iand()
                ._int(8)
                .ishl()
                .ior()
                ._var(ALOAD, bytesVar)
                ._var(ILOAD, bVar)
                ._int(3)
                .iadd()
                .baload()
                ._int(0xFF)
                .iand()
                .ior()
                ._var(ILOAD, kVar)
                ._var(ILOAD, iVar)
                ._int(packMul)
                .imul()
                .iadd()
                .ixor()
                .iastore()
                .iinc(iVar, 1)
                ._goto(loop)
                .label(done)
                ._var(ALOAD, outVar)
                ._areturn();
        return m;
    }

    private static JMethod generateLoadClass(Context context, JClass vm, JField clsPoolField, JMethod decStr, int clsSalt) {
        var desc = "(Ljava/lang/invoke/MethodHandles$Lookup;I)Ljava/lang/Class;";
        var m = vm.createMethod(ACC_PRIVATE | ACC_STATIC, context.dictionary().newMethodName(vm, desc), desc);
        int lookupVar = m.allocVar();
        int idxVar = m.allocVar(Type.INT_TYPE);
        new InsnBuilder(m.insns())
                .label(new LabelNode())
                .field(GETSTATIC, vm.name(), clsPoolField.name(), clsPoolField.desc())
                ._var(ILOAD, idxVar)
                .aaload()
                ._var(ILOAD, idxVar)
                ._int(clsSalt)
                .ixor()
                .method(INVOKESTATIC, vm.name(), decStr.name(), decStr.desc())
                ._int(0)
                ._var(ALOAD, lookupVar)
                .method(INVOKEVIRTUAL, "java/lang/invoke/MethodHandles$Lookup", "lookupClass", "()Ljava/lang/Class;")
                .method(INVOKEVIRTUAL, "java/lang/Class", "getClassLoader", "()Ljava/lang/ClassLoader;")
                .method(INVOKESTATIC, "java/lang/Class", "forName", "(Ljava/lang/String;ZLjava/lang/ClassLoader;)Ljava/lang/Class;")
                ._areturn();
        return m;
    }

    private static void emitUnmaskedLoadIndexed(InsnBuilder b, int pVar, int mVar, int baseVar, int iVar) {
        b._var(ALOAD, pVar)._var(ILOAD, baseVar)._var(ILOAD, iVar).iadd().laload()
                ._var(ALOAD, mVar)._var(ILOAD, baseVar)._var(ILOAD, iVar).iadd().laload()
                .lxor();
    }

    private static void emitMaskedStoreInvoke(
            InsnBuilder b,
            JClass vm,
            JMethod sboxArxMethod,
            int pVar,
            int mVar,
            int dstVar,
            int retTmpVar,
            int maskTmpVar,
            VmIsa isa
    ) {
        b._var(LSTORE, retTmpVar)
                ._var(ALOAD, mVar)._var(ILOAD, dstVar).laload()
                ._long(isa.regMaskAdd)
                .method(INVOKESTATIC, vm.name(), sboxArxMethod.name(), sboxArxMethod.desc())
                ._var(LSTORE, maskTmpVar)
                ._var(ALOAD, mVar)._var(ILOAD, dstVar)._var(LLOAD, maskTmpVar).lastore()
                ._var(ALOAD, pVar)._var(ILOAD, dstVar)._var(LLOAD, retTmpVar)._var(LLOAD, maskTmpVar).lxor().lastore()
                ._return();
    }

    private static JMethod generateInvokeMember(
            Context context,
            JClass vm,
            JField memPoolField,
            JField mhCacheField,
            JField mhTypeCacheField,
            JMethod decStr,
            JMethod sboxArxMethod,
            VmIsa isa
    ) {
        var desc = "(Ljava/lang/invoke/MethodHandles$Lookup;I[J[J[Ljava/lang/Object;II)V";
        var m = vm.createMethod(ACC_PRIVATE | ACC_STATIC, context.dictionary().newMethodName(vm, desc), desc);
        int lookupVar = m.allocVar();
        int idxVar = m.allocVar(Type.INT_TYPE);
        int pVar = m.allocVar();
        int mVar = m.allocVar();
        int rVar = m.allocVar();
        int baseVar = m.allocVar(Type.INT_TYPE);
        int dstVar = m.allocVar(Type.INT_TYPE);

        int mhVar = m.allocVar();
        int partsVar = m.allocVar();
        int kindVar = m.allocVar(Type.INT_TYPE);
        int loaderVar = m.allocVar();
        int ownerClsVar = m.allocVar();
        int nameVar = m.allocVar();
        int descStrVar = m.allocVar();
        int mtVar = m.allocVar();
        int argCountVar = m.allocVar(Type.INT_TYPE);
        int argsVar = m.allocVar();
        int iVar = m.allocVar(Type.INT_TYPE);
        int ptVar = m.allocVar();
        int resVar = m.allocVar();
        int rtVar = m.allocVar();
        int retTmpVar = m.allocVar(Type.LONG_TYPE);
        int maskTmpVar = m.allocVar(Type.LONG_TYPE);

        var haveMh = new LabelNode();
        var kStatic = new LabelNode();
        var kVirtual = new LabelNode();
        var kSpecial = new LabelNode();
        var kCtor = new LabelNode();
        var kGetStatic = new LabelNode();
        var kPutStatic = new LabelNode();
        var kGetField = new LabelNode();
        var kPutField = new LabelNode();
        var kDone = new LabelNode();
        var argLoop = new LabelNode();
        var argDone = new LabelNode();
        var checkLong = new LabelNode();
        var checkBool = new LabelNode();
        var checkByte = new LabelNode();
        var checkShort = new LabelNode();
        var checkChar = new LabelNode();
        var checkRef = new LabelNode();
        var argNext = new LabelNode();
        var retVoid = new LabelNode();
        var retBool = new LabelNode();
        var retChar = new LabelNode();
        var retPrim = new LabelNode();
        var retRef = new LabelNode();

        var b = new InsnBuilder(m.insns())
                .label(new LabelNode())
                .field(GETSTATIC, vm.name(), mhCacheField.name(), mhCacheField.desc())
                ._var(ILOAD, idxVar)
                .aaload()
                ._var(ASTORE, mhVar)
                ._var(ALOAD, mhVar)
                .jump(IFNONNULL, haveMh)

                .field(GETSTATIC, vm.name(), memPoolField.name(), memPoolField.desc())
                ._var(ILOAD, idxVar)
                .aaload()
                ._var(ILOAD, idxVar)
                ._int(isa.memSalt)
                .ixor()
                .method(INVOKESTATIC, vm.name(), decStr.name(), decStr.desc())
                ._const("\u001F")
                .method(INVOKEVIRTUAL, "java/lang/String", "split", "(Ljava/lang/String;)[Ljava/lang/String;")
                ._var(ASTORE, partsVar)

                ._var(ALOAD, partsVar)
                ._int(0)
                .aaload()
                .method(INVOKESTATIC, "java/lang/Integer", "parseInt", "(Ljava/lang/String;)I")
                ._var(ISTORE, kindVar)

                ._var(ALOAD, lookupVar)
                .method(INVOKEVIRTUAL, "java/lang/invoke/MethodHandles$Lookup", "lookupClass", "()Ljava/lang/Class;")
                .method(INVOKEVIRTUAL, "java/lang/Class", "getClassLoader", "()Ljava/lang/ClassLoader;")
                ._var(ASTORE, loaderVar)

                ._var(ALOAD, partsVar)
                ._int(1)
                .aaload()
                ._int(0)
                ._var(ALOAD, loaderVar)
                .method(INVOKESTATIC, "java/lang/Class", "forName", "(Ljava/lang/String;ZLjava/lang/ClassLoader;)Ljava/lang/Class;")
                ._var(ASTORE, ownerClsVar)

                ._var(ALOAD, partsVar)
                ._int(2)
                .aaload()
                ._var(ASTORE, nameVar)

                ._var(ALOAD, partsVar)
                ._int(3)
                .aaload()
                ._var(ASTORE, descStrVar)

                ._var(ILOAD, kindVar)
                .tableswitch(kDone, 0, 7, new LabelNode[]{kStatic, kVirtual, kSpecial, kCtor, kGetStatic, kPutStatic, kGetField, kPutField})

                .label(kStatic)
                ._var(ALOAD, lookupVar)
                ._var(ALOAD, ownerClsVar)
                ._var(ALOAD, nameVar)
                ._var(ALOAD, descStrVar)
                ._var(ALOAD, loaderVar)
                .method(INVOKESTATIC, "java/lang/invoke/MethodType", "fromMethodDescriptorString", "(Ljava/lang/String;Ljava/lang/ClassLoader;)Ljava/lang/invoke/MethodType;")
                .method(INVOKEVIRTUAL, "java/lang/invoke/MethodHandles$Lookup", "findStatic", "(Ljava/lang/Class;Ljava/lang/String;Ljava/lang/invoke/MethodType;)Ljava/lang/invoke/MethodHandle;")
                ._var(ASTORE, mhVar)
                ._goto(kDone)

                .label(kVirtual)
                ._var(ALOAD, lookupVar)
                ._var(ALOAD, ownerClsVar)
                ._var(ALOAD, nameVar)
                ._var(ALOAD, descStrVar)
                ._var(ALOAD, loaderVar)
                .method(INVOKESTATIC, "java/lang/invoke/MethodType", "fromMethodDescriptorString", "(Ljava/lang/String;Ljava/lang/ClassLoader;)Ljava/lang/invoke/MethodType;")
                .method(INVOKEVIRTUAL, "java/lang/invoke/MethodHandles$Lookup", "findVirtual", "(Ljava/lang/Class;Ljava/lang/String;Ljava/lang/invoke/MethodType;)Ljava/lang/invoke/MethodHandle;")
                ._var(ASTORE, mhVar)
                ._goto(kDone)

                .label(kSpecial)
                ._var(ALOAD, lookupVar)
                ._var(ALOAD, ownerClsVar)
                ._var(ALOAD, nameVar)
                ._var(ALOAD, descStrVar)
                ._var(ALOAD, loaderVar)
                .method(INVOKESTATIC, "java/lang/invoke/MethodType", "fromMethodDescriptorString", "(Ljava/lang/String;Ljava/lang/ClassLoader;)Ljava/lang/invoke/MethodType;")
                ._var(ALOAD, lookupVar)
                .method(INVOKEVIRTUAL, "java/lang/invoke/MethodHandles$Lookup", "lookupClass", "()Ljava/lang/Class;")
                .method(INVOKEVIRTUAL, "java/lang/invoke/MethodHandles$Lookup", "findSpecial", "(Ljava/lang/Class;Ljava/lang/String;Ljava/lang/invoke/MethodType;Ljava/lang/Class;)Ljava/lang/invoke/MethodHandle;")
                ._var(ASTORE, mhVar)
                ._goto(kDone)

                .label(kCtor)
                ._var(ALOAD, lookupVar)
                ._var(ALOAD, ownerClsVar)
                ._var(ALOAD, descStrVar)
                ._var(ALOAD, loaderVar)
                .method(INVOKESTATIC, "java/lang/invoke/MethodType", "fromMethodDescriptorString", "(Ljava/lang/String;Ljava/lang/ClassLoader;)Ljava/lang/invoke/MethodType;")
                .method(INVOKEVIRTUAL, "java/lang/invoke/MethodHandles$Lookup", "findConstructor", "(Ljava/lang/Class;Ljava/lang/invoke/MethodType;)Ljava/lang/invoke/MethodHandle;")
                ._var(ASTORE, mhVar)
                ._goto(kDone)

                .label(kGetStatic)
                ._var(ALOAD, lookupVar)
                ._var(ALOAD, ownerClsVar)
                ._var(ALOAD, nameVar)
                ._const("()")
                ._var(ALOAD, descStrVar)
                .method(INVOKEVIRTUAL, "java/lang/String", "concat", "(Ljava/lang/String;)Ljava/lang/String;")
                ._var(ALOAD, loaderVar)
                .method(INVOKESTATIC, "java/lang/invoke/MethodType", "fromMethodDescriptorString", "(Ljava/lang/String;Ljava/lang/ClassLoader;)Ljava/lang/invoke/MethodType;")
                .method(INVOKEVIRTUAL, "java/lang/invoke/MethodType", "returnType", "()Ljava/lang/Class;")
                .method(INVOKEVIRTUAL, "java/lang/invoke/MethodHandles$Lookup", "findStaticGetter", "(Ljava/lang/Class;Ljava/lang/String;Ljava/lang/Class;)Ljava/lang/invoke/MethodHandle;")
                ._var(ASTORE, mhVar)
                ._goto(kDone)

                .label(kPutStatic)
                ._var(ALOAD, lookupVar)
                ._var(ALOAD, ownerClsVar)
                ._var(ALOAD, nameVar)
                ._const("()")
                ._var(ALOAD, descStrVar)
                .method(INVOKEVIRTUAL, "java/lang/String", "concat", "(Ljava/lang/String;)Ljava/lang/String;")
                ._var(ALOAD, loaderVar)
                .method(INVOKESTATIC, "java/lang/invoke/MethodType", "fromMethodDescriptorString", "(Ljava/lang/String;Ljava/lang/ClassLoader;)Ljava/lang/invoke/MethodType;")
                .method(INVOKEVIRTUAL, "java/lang/invoke/MethodType", "returnType", "()Ljava/lang/Class;")
                .method(INVOKEVIRTUAL, "java/lang/invoke/MethodHandles$Lookup", "findStaticSetter", "(Ljava/lang/Class;Ljava/lang/String;Ljava/lang/Class;)Ljava/lang/invoke/MethodHandle;")
                ._var(ASTORE, mhVar)
                ._goto(kDone)

                .label(kGetField)
                ._var(ALOAD, lookupVar)
                ._var(ALOAD, ownerClsVar)
                ._var(ALOAD, nameVar)
                ._const("()")
                ._var(ALOAD, descStrVar)
                .method(INVOKEVIRTUAL, "java/lang/String", "concat", "(Ljava/lang/String;)Ljava/lang/String;")
                ._var(ALOAD, loaderVar)
                .method(INVOKESTATIC, "java/lang/invoke/MethodType", "fromMethodDescriptorString", "(Ljava/lang/String;Ljava/lang/ClassLoader;)Ljava/lang/invoke/MethodType;")
                .method(INVOKEVIRTUAL, "java/lang/invoke/MethodType", "returnType", "()Ljava/lang/Class;")
                .method(INVOKEVIRTUAL, "java/lang/invoke/MethodHandles$Lookup", "findGetter", "(Ljava/lang/Class;Ljava/lang/String;Ljava/lang/Class;)Ljava/lang/invoke/MethodHandle;")
                ._var(ASTORE, mhVar)
                ._goto(kDone)

                .label(kPutField)
                ._var(ALOAD, lookupVar)
                ._var(ALOAD, ownerClsVar)
                ._var(ALOAD, nameVar)
                ._const("()")
                ._var(ALOAD, descStrVar)
                .method(INVOKEVIRTUAL, "java/lang/String", "concat", "(Ljava/lang/String;)Ljava/lang/String;")
                ._var(ALOAD, loaderVar)
                .method(INVOKESTATIC, "java/lang/invoke/MethodType", "fromMethodDescriptorString", "(Ljava/lang/String;Ljava/lang/ClassLoader;)Ljava/lang/invoke/MethodType;")
                .method(INVOKEVIRTUAL, "java/lang/invoke/MethodType", "returnType", "()Ljava/lang/Class;")
                .method(INVOKEVIRTUAL, "java/lang/invoke/MethodHandles$Lookup", "findSetter", "(Ljava/lang/Class;Ljava/lang/String;Ljava/lang/Class;)Ljava/lang/invoke/MethodHandle;")
                ._var(ASTORE, mhVar)

                .label(kDone)
                ._var(ALOAD, mhVar)
                .method(INVOKEVIRTUAL, "java/lang/invoke/MethodHandle", "asFixedArity", "()Ljava/lang/invoke/MethodHandle;")
                ._var(ASTORE, mhVar)
                ._var(ALOAD, mhVar)
                .method(INVOKEVIRTUAL, "java/lang/invoke/MethodHandle", "type", "()Ljava/lang/invoke/MethodType;")
                ._var(ASTORE, mtVar)
                .field(GETSTATIC, vm.name(), mhTypeCacheField.name(), mhTypeCacheField.desc())
                ._var(ILOAD, idxVar)
                ._var(ALOAD, mtVar)
                .aastore()
                ._var(ALOAD, mhVar)
                .add(new LdcInsnNode(Type.getType("[Ljava/lang/Object;")))
                ._var(ALOAD, mtVar)
                .method(INVOKEVIRTUAL, "java/lang/invoke/MethodType", "parameterCount", "()I")
                .method(INVOKEVIRTUAL, "java/lang/invoke/MethodHandle", "asSpreader", "(Ljava/lang/Class;I)Ljava/lang/invoke/MethodHandle;")
                .add(new LdcInsnNode(Type.getType("Ljava/lang/Object;")))
                .add(new LdcInsnNode(Type.getType("[Ljava/lang/Object;")))
                .method(INVOKESTATIC, "java/lang/invoke/MethodType", "methodType", "(Ljava/lang/Class;Ljava/lang/Class;)Ljava/lang/invoke/MethodType;")
                .method(INVOKEVIRTUAL, "java/lang/invoke/MethodHandle", "asType", "(Ljava/lang/invoke/MethodType;)Ljava/lang/invoke/MethodHandle;")
                ._var(ASTORE, mhVar)
                .field(GETSTATIC, vm.name(), mhCacheField.name(), mhCacheField.desc())
                ._var(ILOAD, idxVar)
                ._var(ALOAD, mhVar)
                .aastore()

                .label(haveMh)
                .field(GETSTATIC, vm.name(), mhTypeCacheField.name(), mhTypeCacheField.desc())
                ._var(ILOAD, idxVar)
                .aaload()
                ._var(ASTORE, mtVar)
                ._var(ALOAD, mtVar)
                .method(INVOKEVIRTUAL, "java/lang/invoke/MethodType", "parameterCount", "()I")
                ._var(ISTORE, argCountVar)
                ._var(ILOAD, argCountVar)
                .anewarray("java/lang/Object")
                ._var(ASTORE, argsVar)
                ._int(0)
                ._var(ISTORE, iVar)

                .label(argLoop)
                ._var(ILOAD, iVar)
                ._var(ILOAD, argCountVar)
                .jump(IF_ICMPGE, argDone)
                ._var(ALOAD, mtVar)
                ._var(ILOAD, iVar)
                .method(INVOKEVIRTUAL, "java/lang/invoke/MethodType", "parameterType", "(I)Ljava/lang/Class;")
                ._var(ASTORE, ptVar)

                ._var(ALOAD, ptVar)
                .field(GETSTATIC, "java/lang/Integer", "TYPE", "Ljava/lang/Class;")
                .jump(IF_ACMPNE, checkLong)
                ._var(ALOAD, argsVar)
                ._var(ILOAD, iVar);
        emitUnmaskedLoadIndexed(b, pVar, mVar, baseVar, iVar);
        b.l2i()
                .method(INVOKESTATIC, "java/lang/Integer", "valueOf", "(I)Ljava/lang/Integer;")
                .aastore()
                ._goto(argNext)

                .label(checkLong)
                ._var(ALOAD, ptVar)
                .field(GETSTATIC, "java/lang/Long", "TYPE", "Ljava/lang/Class;")
                .jump(IF_ACMPNE, checkBool)
                ._var(ALOAD, argsVar)
                ._var(ILOAD, iVar);
        emitUnmaskedLoadIndexed(b, pVar, mVar, baseVar, iVar);
        b.method(INVOKESTATIC, "java/lang/Long", "valueOf", "(J)Ljava/lang/Long;")
                .aastore()
                ._goto(argNext)

                .label(checkBool)
                ._var(ALOAD, ptVar)
                .field(GETSTATIC, "java/lang/Boolean", "TYPE", "Ljava/lang/Class;")
                .jump(IF_ACMPNE, checkByte)
                ._var(ALOAD, argsVar)
                ._var(ILOAD, iVar);
        emitUnmaskedLoadIndexed(b, pVar, mVar, baseVar, iVar);
        b.l2i()
                ._int(0)
                .method(INVOKESTATIC, "java/lang/Integer", "compare", "(II)I");
        var bFalse = new LabelNode();
        var bSet = new LabelNode();
        b.jump(IFEQ, bFalse)
                ._int(1)
                ._goto(bSet)
                .label(bFalse)
                ._int(0)
                .label(bSet)
                .method(INVOKESTATIC, "java/lang/Boolean", "valueOf", "(Z)Ljava/lang/Boolean;")
                .aastore()
                ._goto(argNext)

                .label(checkByte)
                ._var(ALOAD, ptVar)
                .field(GETSTATIC, "java/lang/Byte", "TYPE", "Ljava/lang/Class;")
                .jump(IF_ACMPNE, checkShort)
                ._var(ALOAD, argsVar)
                ._var(ILOAD, iVar);
        emitUnmaskedLoadIndexed(b, pVar, mVar, baseVar, iVar);
        b.l2i()
                .i2b()
                .method(INVOKESTATIC, "java/lang/Byte", "valueOf", "(B)Ljava/lang/Byte;")
                .aastore()
                ._goto(argNext)

                .label(checkShort)
                ._var(ALOAD, ptVar)
                .field(GETSTATIC, "java/lang/Short", "TYPE", "Ljava/lang/Class;")
                .jump(IF_ACMPNE, checkChar)
                ._var(ALOAD, argsVar)
                ._var(ILOAD, iVar);
        emitUnmaskedLoadIndexed(b, pVar, mVar, baseVar, iVar);
        b.l2i()
                .i2s()
                .method(INVOKESTATIC, "java/lang/Short", "valueOf", "(S)Ljava/lang/Short;")
                .aastore()
                ._goto(argNext)

                .label(checkChar)
                ._var(ALOAD, ptVar)
                .field(GETSTATIC, "java/lang/Character", "TYPE", "Ljava/lang/Class;")
                .jump(IF_ACMPNE, checkRef)
                ._var(ALOAD, argsVar)
                ._var(ILOAD, iVar);
        emitUnmaskedLoadIndexed(b, pVar, mVar, baseVar, iVar);
        b.l2i()
                .i2c()
                .method(INVOKESTATIC, "java/lang/Character", "valueOf", "(C)Ljava/lang/Character;")
                .aastore()
                ._goto(argNext)

                .label(checkRef)
                ._var(ALOAD, argsVar)
                ._var(ILOAD, iVar)
                ._var(ALOAD, rVar)
                ._var(ILOAD, baseVar)
                ._var(ILOAD, iVar)
                .iadd()
                .aaload()
                .aastore()

                .label(argNext)
                .iinc(iVar, 1)
                ._goto(argLoop)

                .label(argDone)
                ._var(ALOAD, mhVar)
                ._var(ALOAD, argsVar)
                .method(INVOKEVIRTUAL, "java/lang/invoke/MethodHandle", "invokeExact", "([Ljava/lang/Object;)Ljava/lang/Object;")
                ._var(ASTORE, resVar)

                ._var(ALOAD, mtVar)
                .method(INVOKEVIRTUAL, "java/lang/invoke/MethodType", "returnType", "()Ljava/lang/Class;")
                ._var(ASTORE, rtVar)

                ._var(ALOAD, rtVar)
                .field(GETSTATIC, "java/lang/Void", "TYPE", "Ljava/lang/Class;")
                .jump(IF_ACMPEQ, retVoid)

                ._var(ALOAD, rtVar)
                .field(GETSTATIC, "java/lang/Boolean", "TYPE", "Ljava/lang/Class;")
                .jump(IF_ACMPEQ, retBool)

                ._var(ALOAD, rtVar)
                .field(GETSTATIC, "java/lang/Character", "TYPE", "Ljava/lang/Class;")
                .jump(IF_ACMPEQ, retChar)

                ._var(ALOAD, rtVar)
                .method(INVOKEVIRTUAL, "java/lang/Class", "isPrimitive", "()Z")
                .jump(IFNE, retPrim)
                ._goto(retRef)

                .label(retBool)
                ._var(ALOAD, resVar)
                .type(CHECKCAST, "java/lang/Boolean")
                .method(INVOKEVIRTUAL, "java/lang/Boolean", "booleanValue", "()Z")
                .i2l();
        emitMaskedStoreInvoke(b, vm, sboxArxMethod, pVar, mVar, dstVar, retTmpVar, maskTmpVar, isa);

        b.label(retChar)
                ._var(ALOAD, resVar)
                .type(CHECKCAST, "java/lang/Character")
                .method(INVOKEVIRTUAL, "java/lang/Character", "charValue", "()C")
                .i2l();
        emitMaskedStoreInvoke(b, vm, sboxArxMethod, pVar, mVar, dstVar, retTmpVar, maskTmpVar, isa);

        b.label(retPrim)
                ._var(ALOAD, resVar)
                .type(CHECKCAST, "java/lang/Number")
                .method(INVOKEVIRTUAL, "java/lang/Number", "longValue", "()J");
        emitMaskedStoreInvoke(b, vm, sboxArxMethod, pVar, mVar, dstVar, retTmpVar, maskTmpVar, isa);

        b.label(retRef)
                ._var(ALOAD, rVar)
                ._var(ILOAD, dstVar)
                ._var(ALOAD, resVar)
                .aastore()

                .label(retVoid)
                ._return();

        return m;
    }

    private static JMethod generateNewPrimArr(Context context, JClass vm) {
        var desc = "(II)Ljava/lang/Object;";
        var m = vm.createMethod(ACC_PRIVATE | ACC_STATIC, context.dictionary().newMethodName(vm, desc), desc);
        int typeVar = m.allocVar(Type.INT_TYPE);
        int lenVar = m.allocVar(Type.INT_TYPE);
        var lBool = new LabelNode();
        var lChar = new LabelNode();
        var lByte = new LabelNode();
        var lShort = new LabelNode();
        var lInt = new LabelNode();
        var lLong = new LabelNode();
        var lDef = new LabelNode();
        new InsnBuilder(m.insns())
                .label(new LabelNode())
                ._var(ILOAD, typeVar)
                .lookupswitch(SwitchUtils.createLookup(lDef, Map.of(
                        T_BOOLEAN, lBool, T_CHAR, lChar, T_BYTE, lByte, T_SHORT, lShort, T_INT, lInt, T_LONG, lLong
                )))
                .label(lBool)._var(ILOAD, lenVar).newarray(T_BOOLEAN)._areturn()
                .label(lChar)._var(ILOAD, lenVar).newarray(T_CHAR)._areturn()
                .label(lByte)._var(ILOAD, lenVar).newarray(T_BYTE)._areturn()
                .label(lShort)._var(ILOAD, lenVar).newarray(T_SHORT)._areturn()
                .label(lInt)._var(ILOAD, lenVar).newarray(T_INT)._areturn()
                .label(lLong)._var(ILOAD, lenVar).newarray(T_LONG)._areturn()
                .label(lDef)._null()._areturn();
        return m;
    }

    private static JMethod generateNewObjArr(Context context, JClass vm, JMethod loadCls) {
        var desc = "(Ljava/lang/invoke/MethodHandles$Lookup;II)Ljava/lang/Object;";
        var m = vm.createMethod(ACC_PRIVATE | ACC_STATIC, context.dictionary().newMethodName(vm, desc), desc);
        int lookupVar = m.allocVar();
        int clsIdx = m.allocVar(Type.INT_TYPE);
        int lenVar = m.allocVar(Type.INT_TYPE);
        new InsnBuilder(m.insns())
                .label(new LabelNode())
                ._var(ALOAD, lookupVar)
                ._var(ILOAD, clsIdx)
                .method(INVOKESTATIC, vm.name(), loadCls.name(), loadCls.desc())
                ._var(ILOAD, lenVar)
                .method(INVOKESTATIC, "java/lang/reflect/Array", "newInstance", "(Ljava/lang/Class;I)Ljava/lang/Object;")
                ._areturn();
        return m;
    }

    private static JMethod generatePrimArrLoad(Context context, JClass vm) {
        var desc = "(ILjava/lang/Object;I)J";
        var m = vm.createMethod(ACC_PRIVATE | ACC_STATIC, context.dictionary().newMethodName(vm, desc), desc);
        int kindVar = m.allocVar(Type.INT_TYPE);
        int arrVar = m.allocVar();
        int idxVar = m.allocVar(Type.INT_TYPE);
        var lInt = new LabelNode();
        var lByte = new LabelNode();
        var lBool = new LabelNode();
        var lChar = new LabelNode();
        var lShort = new LabelNode();
        var lLong = new LabelNode();
        var lDef = new LabelNode();
        new InsnBuilder(m.insns())
                .label(new LabelNode())
                ._var(ILOAD, kindVar)
                .tableswitch(lDef, 0, 4, new LabelNode[]{lInt, lByte, lChar, lShort, lLong})
                .label(lInt)
                ._var(ALOAD, arrVar).type(CHECKCAST, "[I")._var(ILOAD, idxVar).iaload().i2l()._lreturn()
                .label(lByte)
                ._var(ALOAD, arrVar).type(INSTANCEOF, "[Z").jump(IFNE, lBool)
                ._var(ALOAD, arrVar).type(CHECKCAST, "[B")._var(ILOAD, idxVar).baload().i2l()._lreturn()
                .label(lBool)
                ._var(ALOAD, arrVar).type(CHECKCAST, "[Z")._var(ILOAD, idxVar).baload().i2l()._lreturn()
                .label(lChar)
                ._var(ALOAD, arrVar).type(CHECKCAST, "[C")._var(ILOAD, idxVar).caload().i2l()._lreturn()
                .label(lShort)
                ._var(ALOAD, arrVar).type(CHECKCAST, "[S")._var(ILOAD, idxVar).saload().i2l()._lreturn()
                .label(lLong)
                ._var(ALOAD, arrVar).type(CHECKCAST, "[J")._var(ILOAD, idxVar).laload()._lreturn()
                .label(lDef)
                ._long(0L)._lreturn();
        return m;
    }

    private static JMethod generatePrimArrStore(Context context, JClass vm) {
        var desc = "(ILjava/lang/Object;IJ)V";
        var m = vm.createMethod(ACC_PRIVATE | ACC_STATIC, context.dictionary().newMethodName(vm, desc), desc);
        int kindVar = m.allocVar(Type.INT_TYPE);
        int arrVar = m.allocVar();
        int idxVar = m.allocVar(Type.INT_TYPE);
        int valVar = m.allocVar(Type.LONG_TYPE);
        var lInt = new LabelNode();
        var lByte = new LabelNode();
        var lBool = new LabelNode();
        var lChar = new LabelNode();
        var lShort = new LabelNode();
        var lLong = new LabelNode();
        var lDef = new LabelNode();
        new InsnBuilder(m.insns())
                .label(new LabelNode())
                ._var(ILOAD, kindVar)
                .tableswitch(lDef, 0, 4, new LabelNode[]{lInt, lByte, lChar, lShort, lLong})
                .label(lInt)
                ._var(ALOAD, arrVar).type(CHECKCAST, "[I")._var(ILOAD, idxVar)._var(LLOAD, valVar).l2i().iastore()._return()
                .label(lByte)
                ._var(ALOAD, arrVar).type(INSTANCEOF, "[Z").jump(IFNE, lBool)
                ._var(ALOAD, arrVar).type(CHECKCAST, "[B")._var(ILOAD, idxVar)._var(LLOAD, valVar).l2i().i2b().bastore()._return()
                .label(lBool)
                ._var(ALOAD, arrVar).type(CHECKCAST, "[Z")._var(ILOAD, idxVar)._var(LLOAD, valVar).l2i().bastore()._return()
                .label(lChar)
                ._var(ALOAD, arrVar).type(CHECKCAST, "[C")._var(ILOAD, idxVar)._var(LLOAD, valVar).l2i().i2c().castore()._return()
                .label(lShort)
                ._var(ALOAD, arrVar).type(CHECKCAST, "[S")._var(ILOAD, idxVar)._var(LLOAD, valVar).l2i().i2s().sastore()._return()
                .label(lLong)
                ._var(ALOAD, arrVar).type(CHECKCAST, "[J")._var(ILOAD, idxVar)._var(LLOAD, valVar).lastore()._return()
                .label(lDef)
                ._return();
        return m;
    }

    private static JMethod generateConv(Context context, JClass vm) {
        var desc = "(IJ)J";
        var m = vm.createMethod(ACC_PRIVATE | ACC_STATIC, context.dictionary().newMethodName(vm, desc), desc);
        int kindVar = m.allocVar(Type.INT_TYPE);
        int valVar = m.allocVar(Type.LONG_TYPE);
        var l0 = new LabelNode();
        var l1 = new LabelNode();
        var l2 = new LabelNode();
        var l3 = new LabelNode();
        var l4 = new LabelNode();
        var ld = new LabelNode();
        new InsnBuilder(m.insns())
                .label(new LabelNode())
                ._var(ILOAD, kindVar)
                .tableswitch(ld, 0, 4, new LabelNode[]{l0, l1, l2, l3, l4})
                .label(l0)._var(LLOAD, valVar).l2i().i2l()._lreturn()
                .label(l1)._var(LLOAD, valVar).l2i().i2l()._lreturn()
                .label(l2)._var(LLOAD, valVar).l2i().i2b().i2l()._lreturn()
                .label(l3)._var(LLOAD, valVar).l2i().i2c().i2l()._lreturn()
                .label(l4)._var(LLOAD, valVar).l2i().i2s().i2l()._lreturn()
                .label(ld)._var(LLOAD, valVar)._lreturn();
        return m;
    }

    private static JMethod generateCmp1(Context context, JClass vm) {
        var desc = "(II)Z";
        var m = vm.createMethod(ACC_PRIVATE | ACC_STATIC, context.dictionary().newMethodName(vm, desc), desc);
        int condVar = m.allocVar(Type.INT_TYPE);
        int vVar = m.allocVar(Type.INT_TYPE);
        var lT = new LabelNode();
        var lF = new LabelNode();
        var c0 = new LabelNode();
        var c1 = new LabelNode();
        var c2 = new LabelNode();
        var c3 = new LabelNode();
        var c4 = new LabelNode();
        var c5 = new LabelNode();
        new InsnBuilder(m.insns())
                .label(new LabelNode())
                ._var(ILOAD, condVar)
                .tableswitch(lF, 0, 5, new LabelNode[]{c0, c1, c2, c3, c4, c5})
                .label(c0)._var(ILOAD, vVar).jump(IFEQ, lT)._goto(lF)
                .label(c1)._var(ILOAD, vVar).jump(IFNE, lT)._goto(lF)
                .label(c2)._var(ILOAD, vVar).jump(IFLT, lT)._goto(lF)
                .label(c3)._var(ILOAD, vVar).jump(IFGE, lT)._goto(lF)
                .label(c4)._var(ILOAD, vVar).jump(IFGT, lT)._goto(lF)
                .label(c5)._var(ILOAD, vVar).jump(IFLE, lT)._goto(lF)
                .label(lT)._int(1)._ireturn()
                .label(lF)._int(0)._ireturn();
        return m;
    }

    private static JMethod generateCmp2(Context context, JClass vm) {
        var desc = "(III)Z";
        var m = vm.createMethod(ACC_PRIVATE | ACC_STATIC, context.dictionary().newMethodName(vm, desc), desc);
        int condVar = m.allocVar(Type.INT_TYPE);
        int aVar = m.allocVar(Type.INT_TYPE);
        int bVar = m.allocVar(Type.INT_TYPE);
        var lT = new LabelNode();
        var lF = new LabelNode();
        var c0 = new LabelNode();
        var c1 = new LabelNode();
        var c2 = new LabelNode();
        var c3 = new LabelNode();
        var c4 = new LabelNode();
        var c5 = new LabelNode();
        new InsnBuilder(m.insns())
                .label(new LabelNode())
                ._var(ILOAD, condVar)
                .tableswitch(lF, 0, 5, new LabelNode[]{c0, c1, c2, c3, c4, c5})
                .label(c0)._var(ILOAD, aVar)._var(ILOAD, bVar).jump(IF_ICMPEQ, lT)._goto(lF)
                .label(c1)._var(ILOAD, aVar)._var(ILOAD, bVar).jump(IF_ICMPNE, lT)._goto(lF)
                .label(c2)._var(ILOAD, aVar)._var(ILOAD, bVar).jump(IF_ICMPLT, lT)._goto(lF)
                .label(c3)._var(ILOAD, aVar)._var(ILOAD, bVar).jump(IF_ICMPGE, lT)._goto(lF)
                .label(c4)._var(ILOAD, aVar)._var(ILOAD, bVar).jump(IF_ICMPGT, lT)._goto(lF)
                .label(c5)._var(ILOAD, aVar)._var(ILOAD, bVar).jump(IF_ICMPLE, lT)._goto(lF)
                .label(lT)._int(1)._ireturn()
                .label(lF)._int(0)._ireturn();
        return m;
    }

    private static JMethod generateRentP(JClass vm, String methodName, JField scratchTlField) {
        var desc = "(I)[J";
        var m = vm.createMethod(ACC_PUBLIC | ACC_STATIC, methodName, desc);
        int szVar = m.allocVar(Type.INT_TYPE);
        int tlVar = m.allocVar();
        int dVar = m.allocVar(Type.INT_TYPE);
        var fallback = new LabelNode();
        new InsnBuilder(m.insns())
                .label(new LabelNode())
                ._var(ILOAD, szVar)._int(64).jump(IF_ICMPGT, fallback)
                .field(GETSTATIC, vm.name(), scratchTlField.name(), scratchTlField.desc())
                .method(INVOKEVIRTUAL, "java/lang/ThreadLocal", "get", "()Ljava/lang/Object;")
                .type(CHECKCAST, "[Ljava/lang/Object;")
                ._var(ASTORE, tlVar)
                ._var(ALOAD, tlVar).jump(IFNULL, fallback)
                ._var(ALOAD, tlVar)._int(0).aaload().type(CHECKCAST, "[I")._int(0).iaload()._var(ISTORE, dVar)
                ._var(ILOAD, dVar)._int(4).jump(IF_ICMPGE, fallback)
                ._var(ALOAD, tlVar)._var(ILOAD, dVar)._int(4).imul()._int(4).iadd().aaload()
                .type(CHECKCAST, "[J")._areturn()
                .label(fallback)
                ._var(ILOAD, szVar).newarray(T_LONG)._areturn();
        return m;
    }

    private static JMethod generateRethrow(Context context, JClass vm) {
        var desc = "(Ljava/lang/Throwable;)Ljava/lang/RuntimeException;";
        var m = vm.createMethod(ACC_PRIVATE | ACC_STATIC, context.dictionary().newMethodName(vm, desc), desc);
        int tVar = m.allocVar();
        new InsnBuilder(m.insns())
                .label(new LabelNode())
                ._var(ALOAD, tVar)
                .athrow();
        return m;
    }

    @SuppressWarnings("unchecked")
    private static JMethod generateExec(
            Context context,
            JClass vm,
            VmIsa isa,
            JClass probeClass,
            JField probeInstanceField,
            JField probeWalkerField,
            JField codeField,
            JField initRkField,
            JField strPoolField,
            JField swField,
            JField wbXorField,
            JField wbAndField,
            JField wbOrField,
            JField verifiedOwnerField,
            JField verifiedHashField,
            JField scratchTlField,
            JField regCountField,
            JMethod decStr,
            JMethod loadCls,
            JMethod invokeMem,
            JMethod newPrimArr,
            JMethod newObjArr,
            JMethod primLoad,
            JMethod primStore,
            JMethod convMethod,
            JMethod cmp1Method,
            JMethod cmp2Method,
            JMethod rethrowMethod,
            JMethod sboxArxMethod,
            JMethod nextKeyMethod,
            JMethod wbEncBin32Method,
            JMethod wbEncAddSub32Method,
            JMethod wbEncBlinded32Method,
            JMethod wbEncLongStepMethod
    ) {
        var exec = vm.createMethod(ACC_PUBLIC | ACC_STATIC, context.dictionary().newMethodName(vm, EXEC_DESC), EXEC_DESC);
        int lookupVar = exec.allocVar();
        int midVar = exec.allocVar(Type.INT_TYPE);
        int tokVar = exec.allocVar(Type.INT_TYPE);
        int pVar = exec.allocVar();
        int rVar = exec.allocVar();

        int codeVar = exec.allocVar();
        int stateVar = exec.allocVar();
        int mVar = exec.allocVar();
        int saccBoxVar = exec.allocVar();
        int opVar = exec.allocVar(Type.INT_TYPE);
        int a0 = exec.allocVar(Type.INT_TYPE);
        int a1 = exec.allocVar(Type.INT_TYPE);
        int a2 = exec.allocVar(Type.INT_TYPE);
        int a3 = exec.allocVar(Type.INT_TYPE);
        int a4 = exec.allocVar(Type.INT_TYPE);
        int a5 = exec.allocVar(Type.INT_TYPE);
        int swArrVar = exec.allocVar();
        int swIdxVar = exec.allocVar(Type.INT_TYPE);
        int swKeyVar = exec.allocVar(Type.INT_TYPE);
        int tmpI0 = exec.allocVar(Type.INT_TYPE);
        int tmpI1 = exec.allocVar(Type.INT_TYPE);
        int tmpI2 = exec.allocVar(Type.INT_TYPE);
        int tmpI3 = exec.allocVar(Type.INT_TYPE);
        int tmpI4 = exec.allocVar(Type.INT_TYPE);
        int tmpI5 = exec.allocVar(Type.INT_TYPE);
        int tmpL0 = exec.allocVar(Type.LONG_TYPE);
        int tmpL1 = exec.allocVar(Type.LONG_TYPE);
        int tmpL2 = exec.allocVar(Type.LONG_TYPE);
        int tmpL3 = exec.allocVar(Type.LONG_TYPE);
        int tlArrVar = exec.allocVar();
        int busyVar = exec.allocVar();
        int pooledVar = exec.allocVar(Type.INT_TYPE);
        int retObjVar = exec.allocVar();
        int nRegsVar = exec.allocVar(Type.INT_TYPE);

        var fetchDesc = "([I[II)I";
        var fetchMethod = vm.createMethod(ACC_PRIVATE | ACC_STATIC, context.dictionary().newMethodName(vm, fetchDesc), fetchDesc);
        int fCode = fetchMethod.allocVar();
        int fSt = fetchMethod.allocVar();
        int fTok = fetchMethod.allocVar(Type.INT_TYPE);
        int fPc = fetchMethod.allocVar(Type.INT_TYPE);
        int fRk = fetchMethod.allocVar(Type.INT_TYPE);
        int fW = fetchMethod.allocVar(Type.INT_TYPE);
        int fX = fetchMethod.allocVar(Type.INT_TYPE);
        new InsnBuilder(fetchMethod.insns())
                .label(new LabelNode())
                ._var(ALOAD, fSt)._int(0).iaload()._var(ISTORE, fPc)
                ._var(ALOAD, fSt)._int(1).iaload()._var(ISTORE, fRk)
                ._var(ALOAD, fCode)._var(ILOAD, fPc).iaload()
                ._var(ILOAD, fPc)._int(isa.k1).imul()
                ._var(ILOAD, fRk).ixor()
                ._var(ILOAD, fTok).ixor()
                .ixor()
                ._var(ISTORE, fW)
                ._var(ILOAD, fRk)._var(ILOAD, fW).ixor()._var(ISTORE, fX)
                ._var(ALOAD, fSt)._int(1)
                ._var(ILOAD, fX)._int(isa.rkRot).ishl()
                ._var(ILOAD, fX)._int(32 - isa.rkRot).iushr()
                .ior()
                ._int(isa.rkMul).imul()
                ._int(isa.rkAdd).iadd()
                .iastore()
                ._var(ALOAD, fSt)._int(0)._var(ILOAD, fPc)._int(1).iadd().iastore()
                ._var(ILOAD, fW)._ireturn();

        var seedInputLoop = new LabelNode();
        var seedInputDone = new LabelNode();
        var initMaskLoop = new LabelNode();
        var initMaskDone = new LabelNode();
        var loop = new LabelNode();
        var dflt = new LabelNode();
        var trapLbl = new LabelNode();

        var cases = new LinkedHashMap<Integer, LabelNode>();
        var lPmov = mapSingle(cases, isa.opPmov);
        var lRmov = mapSingle(cases, isa.opRmov);
        var lLdi = mapSingle(cases, isa.opLdi);
        var lLdl = mapSingle(cases, isa.opLdl);
        var lLdNull = mapSingle(cases, isa.opLdNull);
        var lLdStr = mapSingle(cases, isa.opLdStr);
        var lLdCls = mapSingle(cases, isa.opLdCls);
        var lIinc = mapSingle(cases, isa.opIinc);

        var lIadd = mapDistinctAliases(cases, isa.opIadd);
        var lIsub = mapDistinctAliases(cases, isa.opIsub);
        var lImul = mapDistinctAliases(cases, isa.opImul);
        var lIdiv = mapAliases(cases, isa.opIdiv);
        var lIrem = mapAliases(cases, isa.opIrem);
        var lIxor = mapDistinctAliases(cases, isa.opIxor);
        var lIand = mapDistinctAliases(cases, isa.opIand);
        var lIor = mapDistinctAliases(cases, isa.opIor);
        var lIshl = mapAliases(cases, isa.opIshl);
        var lIshr = mapAliases(cases, isa.opIshr);
        var lIushr = mapAliases(cases, isa.opIushr);
        var lIneg = mapAliases(cases, isa.opIneg);

        var lLadd = mapDistinctAliases(cases, isa.opLadd);
        var lLsub = mapDistinctAliases(cases, isa.opLsub);
        var lLmul = mapAliases(cases, isa.opLmul);
        var lLdiv = mapAliases(cases, isa.opLdiv);
        var lLrem = mapAliases(cases, isa.opLrem);
        var lLxor = mapDistinctAliases(cases, isa.opLxor);
        var lLand = mapAliases(cases, isa.opLand);
        var lLor = mapAliases(cases, isa.opLor);
        var lLshl = mapAliases(cases, isa.opLshl);
        var lLshr = mapAliases(cases, isa.opLshr);
        var lLushr = mapAliases(cases, isa.opLushr);
        var lLneg = mapAliases(cases, isa.opLneg);
        var lLcmp = mapSingle(cases, isa.opLcmp);

        var lFusedIaddIxor = mapSingle(cases, isa.opFusedIaddIxor);
        var lFusedImulIadd = mapSingle(cases, isa.opFusedImulIadd);
        var lFusedIxorIadd = mapSingle(cases, isa.opFusedIxorIadd);

        var lConv = mapSingle(cases, isa.opConv);
        var lNewArr = mapSingle(cases, isa.opNewArr);
        var lANewArr = mapSingle(cases, isa.opANewArr);
        var lArrLen = mapSingle(cases, isa.opArrLen);
        var lPALoad = mapSingle(cases, isa.opPALoad);
        var lPAStore = mapSingle(cases, isa.opPAStore);
        var lAALoad = mapSingle(cases, isa.opAALoad);
        var lAAStore = mapSingle(cases, isa.opAAStore);

        var lRekey = mapSingle(cases, isa.opRekey);
        var lJmp = mapSingle(cases, isa.opJmp);
        var lBr1 = mapSingle(cases, isa.opBr1);
        var lBr2 = mapSingle(cases, isa.opBr2);
        var lBrNull = mapSingle(cases, isa.opBrNull);
        var lBrRef = mapSingle(cases, isa.opBrRef);
        var lSwitch = mapSingle(cases, isa.opSwitch);

        var lCast = mapSingle(cases, isa.opCast);
        var lInstOf = mapSingle(cases, isa.opInstOf);
        var lCall = mapSingle(cases, isa.opCall);
        var lRetV = mapSingle(cases, isa.opRetV);
        var lRetP = mapSingle(cases, isa.opRetP);
        var lRetR = mapSingle(cases, isa.opRetR);
        var lThrow = mapSingle(cases, isa.opThrow);

        for (int decoyOp : isa.decoyOps) {
            cases.put(decoyOp, trapLbl);
        }

        Map<Integer, LabelNode>[] buckets = new LinkedHashMap[4];
        LabelNode[] bucketLabels = new LabelNode[4];
        for (int k = 0; k < 4; k++) {
            buckets[k] = new LinkedHashMap<>();
            bucketLabels[k] = new LabelNode();
        }
        for (var e : cases.entrySet()) {
            int bk = (e.getKey() ^ isa.bucketMask) & 3;
            buckets[bk].put(e.getKey(), e.getValue());
        }

        var callerSlow = new LabelNode();
        var callerReady = new LabelNode();
        var b = new InsnBuilder(exec.insns())
                .label(new LabelNode())
                ._var(ALOAD, lookupVar)
                .jump(IFNULL, callerSlow)
                ._var(ALOAD, lookupVar)
                .method(INVOKEVIRTUAL, "java/lang/invoke/MethodHandles$Lookup", "lookupModes", "()I")
                ._int(2).iand()
                .jump(IFEQ, callerSlow)
                .field(GETSTATIC, vm.name(), verifiedOwnerField.name(), verifiedOwnerField.desc())
                ._var(ILOAD, midVar).aaload()
                ._var(ALOAD, lookupVar)
                .method(INVOKEVIRTUAL, "java/lang/invoke/MethodHandles$Lookup", "lookupClass", "()Ljava/lang/Class;")
                .jump(IF_ACMPNE, callerSlow)
                .field(GETSTATIC, vm.name(), verifiedHashField.name(), verifiedHashField.desc())
                ._var(ILOAD, midVar).laload()
                ._var(LSTORE, tmpL0)
                ._goto(callerReady)
                .label(callerSlow)
                .field(GETSTATIC, probeClass.name(), probeWalkerField.name(), probeWalkerField.desc())
                .field(GETSTATIC, probeClass.name(), probeInstanceField.name(), probeInstanceField.desc())
                .method(INVOKEVIRTUAL, "java/lang/StackWalker", "walk", "(Ljava/util/function/Function;)Ljava/lang/Object;")
                .type(CHECKCAST, "java/lang/Long")
                .method(INVOKEVIRTUAL, "java/lang/Long", "longValue", "()J")
                ._var(LSTORE, tmpL0)
                ._var(ALOAD, lookupVar).jump(IFNULL, callerReady)
                .field(GETSTATIC, vm.name(), verifiedOwnerField.name(), verifiedOwnerField.desc())
                ._var(ILOAD, midVar).aaload().jump(IFNONNULL, callerReady)
                ._var(ALOAD, lookupVar)
                .method(INVOKEVIRTUAL, "java/lang/invoke/MethodHandles$Lookup", "lookupModes", "()I")
                ._int(2).iand().jump(IFEQ, callerReady)
                .field(GETSTATIC, vm.name(), verifiedHashField.name(), verifiedHashField.desc())
                ._var(ILOAD, midVar)._var(LLOAD, tmpL0).lastore()
                .field(GETSTATIC, vm.name(), verifiedOwnerField.name(), verifiedOwnerField.desc())
                ._var(ILOAD, midVar)
                ._var(ALOAD, lookupVar)
                .method(INVOKEVIRTUAL, "java/lang/invoke/MethodHandles$Lookup", "lookupClass", "()Ljava/lang/Class;")
                .aastore()
                .label(callerReady)
                ._var(ILOAD, tokVar)
                ._var(LLOAD, tmpL0).l2i().ixor()
                ._var(LLOAD, tmpL0)._int(32).lushr().l2i().ixor()
                ._var(ISTORE, tokVar);
        var tlReady = new LabelNode();
        var poolAlloc = new LabelNode();
        var poolDone = new LabelNode();
        var tryStart = new LabelNode();
        var tryEnd = new LabelNode();
        var catchLbl = new LabelNode();
        exec.core().tryCatchBlocks.add(new TryCatchBlockNode(tryStart, tryEnd, catchLbl, null));
        b.field(GETSTATIC, vm.name(), regCountField.name(), regCountField.desc())
                ._var(ILOAD, midVar).iaload()._var(ISTORE, nRegsVar)
                .field(GETSTATIC, vm.name(), scratchTlField.name(), scratchTlField.desc())
                .method(INVOKEVIRTUAL, "java/lang/ThreadLocal", "get", "()Ljava/lang/Object;")
                .type(CHECKCAST, "[Ljava/lang/Object;")
                ._var(ASTORE, tlArrVar)
                ._var(ALOAD, tlArrVar).jump(IFNONNULL, tlReady)
                ._int(17).anewarray("java/lang/Object")._var(ASTORE, tlArrVar)
                ._var(ALOAD, tlArrVar)._int(0)._int(1).newarray(T_INT).aastore()
                ._var(ALOAD, tlArrVar)._int(1)._int(2).newarray(T_INT).aastore()
                ._var(ALOAD, tlArrVar)._int(2)._int(1).newarray(T_LONG).aastore()
                ._var(ALOAD, tlArrVar)._int(3)._int(64).newarray(T_LONG).aastore()
                ._var(ALOAD, tlArrVar)._int(4)._int(64).newarray(T_LONG).aastore()
                ._var(ALOAD, tlArrVar)._int(5)._int(2).newarray(T_INT).aastore()
                ._var(ALOAD, tlArrVar)._int(6)._int(1).newarray(T_LONG).aastore()
                ._var(ALOAD, tlArrVar)._int(7)._int(64).newarray(T_LONG).aastore()
                ._var(ALOAD, tlArrVar)._int(8)._int(64).newarray(T_LONG).aastore()
                ._var(ALOAD, tlArrVar)._int(9)._int(2).newarray(T_INT).aastore()
                ._var(ALOAD, tlArrVar)._int(10)._int(1).newarray(T_LONG).aastore()
                ._var(ALOAD, tlArrVar)._int(11)._int(64).newarray(T_LONG).aastore()
                ._var(ALOAD, tlArrVar)._int(12)._int(64).newarray(T_LONG).aastore()
                ._var(ALOAD, tlArrVar)._int(13)._int(2).newarray(T_INT).aastore()
                ._var(ALOAD, tlArrVar)._int(14)._int(1).newarray(T_LONG).aastore()
                ._var(ALOAD, tlArrVar)._int(15)._int(64).newarray(T_LONG).aastore()
                ._var(ALOAD, tlArrVar)._int(16)._int(64).newarray(T_LONG).aastore()
                .field(GETSTATIC, vm.name(), scratchTlField.name(), scratchTlField.desc())
                ._var(ALOAD, tlArrVar)
                .method(INVOKEVIRTUAL, "java/lang/ThreadLocal", "set", "(Ljava/lang/Object;)V")
                .label(tlReady)
                ._var(ALOAD, tlArrVar)._int(0).aaload().type(CHECKCAST, "[I")._var(ASTORE, busyVar)
                ._var(ALOAD, busyVar)._int(0).iaload()._var(ISTORE, tmpI0)
                ._var(ILOAD, tmpI0)._int(4).jump(IF_ICMPGE, poolAlloc)
                ._var(ILOAD, nRegsVar)._int(64).jump(IF_ICMPGT, poolAlloc)
                ._var(ALOAD, busyVar)._int(0)._var(ILOAD, tmpI0)._int(1).iadd().iastore()
                ._int(1)._var(ISTORE, pooledVar)
                ._var(ILOAD, tmpI0)._int(4).imul()._int(1).iadd()._var(ISTORE, tmpI0)
                ._var(ALOAD, tlArrVar)._var(ILOAD, tmpI0).aaload().type(CHECKCAST, "[I")._var(ASTORE, stateVar)
                ._var(ALOAD, tlArrVar)._var(ILOAD, tmpI0)._int(1).iadd().aaload().type(CHECKCAST, "[J")._var(ASTORE, saccBoxVar)
                ._var(ALOAD, tlArrVar)._var(ILOAD, tmpI0)._int(2).iadd().aaload().type(CHECKCAST, "[J")._var(ASTORE, mVar)
                ._goto(poolDone)
                .label(poolAlloc)
                ._int(0)._var(ISTORE, pooledVar)
                ._int(2).newarray(T_INT)._var(ASTORE, stateVar)
                ._int(1).newarray(T_LONG)._var(ASTORE, saccBoxVar)
                ._var(ILOAD, nRegsVar).newarray(T_LONG)._var(ASTORE, mVar)
                .label(poolDone)
                .label(tryStart)
                .field(GETSTATIC, vm.name(), codeField.name(), codeField.desc())
                ._var(ILOAD, midVar).aaload()._var(ASTORE, codeVar)
                ._var(ALOAD, stateVar)._int(0)._int(0).iastore()
                ._var(ALOAD, stateVar)._int(1)
                .field(GETSTATIC, vm.name(), initRkField.name(), initRkField.desc())
                ._var(ILOAD, midVar).iaload().iastore()
                ._var(ILOAD, tokVar).i2l()._int(32).lshl()
                ._var(ALOAD, stateVar)._int(1).iaload().i2l()._long(0xFFFFFFFFL).land().lxor()
                ._var(ILOAD, midVar).i2l()._long(isa.regMaskMul).lmul().lxor()
                ._var(LSTORE, tmpL0)
                ._int(0)._var(ISTORE, a0)
                .label(seedInputLoop)
                ._var(ILOAD, a0)._var(ILOAD, nRegsVar).jump(IF_ICMPGE, seedInputDone)
                ._var(LLOAD, tmpL0)._var(ALOAD, pVar)._var(ILOAD, a0).laload().lxor()
                ._long(isa.regMaskMul).lmul()._long(isa.regMaskAdd).ladd()._var(LSTORE, tmpL0)
                .iinc(a0, 1)
                ._goto(seedInputLoop)
                .label(seedInputDone);
        for (int r = 0; r < 1; r++) {
            b._var(LLOAD, tmpL0)
                    ._long(isa.arxMix.saltA() ^ ((long) r * isa.regMaskAdd))
                    .method(INVOKESTATIC, vm.name(), sboxArxMethod.name(), sboxArxMethod.desc())
                    ._var(LSTORE, tmpL0);
        }
        b._var(ALOAD, saccBoxVar)._int(0)._var(LLOAD, tmpL0).lastore()
                ._int(0)._var(ISTORE, a0)
                .label(initMaskLoop)
                ._var(ILOAD, a0)._var(ILOAD, nRegsVar).jump(IF_ICMPGE, initMaskDone)
                ._var(LLOAD, tmpL0)._var(ILOAD, a0).i2l()._long(isa.regMaskMul).lmul()
                .method(INVOKESTATIC, vm.name(), sboxArxMethod.name(), sboxArxMethod.desc())
                ._var(LSTORE, tmpL0)
                ._var(ALOAD, mVar)._var(ILOAD, a0)._var(LLOAD, tmpL0).lastore()
                ._var(ALOAD, pVar)._var(ILOAD, a0)
                ._var(ALOAD, pVar)._var(ILOAD, a0).laload()
                ._var(LLOAD, tmpL0).lxor().lastore()
                .iinc(a0, 1)
                ._goto(initMaskLoop)
                .label(initMaskDone)
                ._var(ALOAD, saccBoxVar)._int(0)._var(LLOAD, tmpL0).lastore()
                .label(loop);

        emitFetch(b, vm, fetchMethod, codeVar, stateVar, tokVar, opVar);
        b._var(ILOAD, opVar)
                ._int(isa.bucketMask).ixor()
                ._int(3).iand()
                .tableswitch(dflt, 0, 3, bucketLabels);

        for (int k = 0; k < 4; k++) {
            b.label(bucketLabels[k]);
            if (buckets[k].isEmpty()) {
                b._goto(dflt);
            } else {
                b._var(ILOAD, opVar).lookupswitch(SwitchUtils.createLookup(dflt, buckets[k]));
            }
        }

        b.label(lPmov);
        emitFetch(b, vm, fetchMethod, codeVar, stateVar, tokVar, a0);
        emitFetch(b, vm, fetchMethod, codeVar, stateVar, tokVar, a1);
        emitEncodedReadLong(b, pVar, mVar, a1);
        emitEncodedStoreLong(b, vm, nextKeyMethod, saccBoxVar, pVar, mVar, stateVar, a0, tmpL0, tmpL1);
        b._goto(loop);

        b.label(lRmov);
        emitFetch(b, vm, fetchMethod, codeVar, stateVar, tokVar, a0);
        emitFetch(b, vm, fetchMethod, codeVar, stateVar, tokVar, a1);
        b._var(ALOAD, rVar)._var(ILOAD, a0)._var(ALOAD, rVar)._var(ILOAD, a1).aaload().aastore()._goto(loop);

        b.label(lLdi);
        emitFetch(b, vm, fetchMethod, codeVar, stateVar, tokVar, a0);
        emitFetch(b, vm, fetchMethod, codeVar, stateVar, tokVar, a1);
        b._var(ILOAD, a1).i2l();
        emitEncodedStoreLong(b, vm, nextKeyMethod, saccBoxVar, pVar, mVar, stateVar, a0, tmpL0, tmpL1);
        b._goto(loop);

        b.label(lLdl);
        emitFetch(b, vm, fetchMethod, codeVar, stateVar, tokVar, a0);
        emitFetch(b, vm, fetchMethod, codeVar, stateVar, tokVar, a1);
        emitFetch(b, vm, fetchMethod, codeVar, stateVar, tokVar, a2);
        b._var(ILOAD, a2).i2l()._int(32).lshl()
                ._var(ILOAD, a1).i2l()._long(0xFFFFFFFFL).land()
                .lor();
        emitEncodedStoreLong(b, vm, nextKeyMethod, saccBoxVar, pVar, mVar, stateVar, a0, tmpL0, tmpL1);
        b._goto(loop);

        b.label(lLdNull);
        emitFetch(b, vm, fetchMethod, codeVar, stateVar, tokVar, a0);
        b._var(ALOAD, rVar)._var(ILOAD, a0)._null().aastore()._goto(loop);

        b.label(lLdStr);
        emitFetch(b, vm, fetchMethod, codeVar, stateVar, tokVar, a0);
        emitFetch(b, vm, fetchMethod, codeVar, stateVar, tokVar, a1);
        b._var(ALOAD, rVar)._var(ILOAD, a0)
                .field(GETSTATIC, vm.name(), strPoolField.name(), strPoolField.desc())
                ._var(ILOAD, a1).aaload()
                ._var(ILOAD, a1)
                .method(INVOKESTATIC, vm.name(), decStr.name(), decStr.desc())
                .aastore()._goto(loop);

        b.label(lLdCls);
        emitFetch(b, vm, fetchMethod, codeVar, stateVar, tokVar, a0);
        emitFetch(b, vm, fetchMethod, codeVar, stateVar, tokVar, a1);
        b._var(ALOAD, rVar)._var(ILOAD, a0)
                ._var(ALOAD, lookupVar)._var(ILOAD, a1)
                .method(INVOKESTATIC, vm.name(), loadCls.name(), loadCls.desc())
                .aastore()._goto(loop);

        b.label(lIinc);
        emitFetch(b, vm, fetchMethod, codeVar, stateVar, tokVar, a0);
        emitFetch(b, vm, fetchMethod, codeVar, stateVar, tokVar, a1);
        b._var(ALOAD, saccBoxVar)._var(ALOAD, stateVar)._var(ILOAD, a0)._int(17).ixor()
                .method(INVOKESTATIC, vm.name(), nextKeyMethod.name(), nextKeyMethod.desc())
                .l2i()._var(ISTORE, tmpI0)
                ._var(ALOAD, saccBoxVar)._var(ALOAD, stateVar)._var(ILOAD, a0)
                .method(INVOKESTATIC, vm.name(), nextKeyMethod.name(), nextKeyMethod.desc())
                ._var(LSTORE, tmpL0)
                ._var(ALOAD, pVar)._var(ILOAD, a0).laload().l2i()
                ._var(ALOAD, mVar)._var(ILOAD, a0).laload().l2i()
                ._var(ILOAD, a1)._var(ILOAD, tmpI0).ixor()
                ._var(ILOAD, tmpI0)
                ._var(LLOAD, tmpL0).l2i()
                ._int(0)
                .method(INVOKESTATIC, vm.name(), wbEncAddSub32Method.name(), wbEncAddSub32Method.desc())
                ._var(ISTORE, tmpI1);
        emitEncodedStoreIntRaw(b, pVar, mVar, a0, tmpI1, tmpL0);
        b._goto(loop);

        emitIntWbAliases(b, lIadd, loop, IADD, vm, fetchMethod, nextKeyMethod, wbEncBin32Method, wbEncAddSub32Method,
                wbEncBlinded32Method, wbXorField, wbAndField, wbOrField, isa, codeVar, stateVar, tokVar, saccBoxVar, pVar, mVar,
                a0, a1, a2, tmpI0, tmpI1, tmpI2, tmpI3, tmpI4, tmpI5, tmpL0);
        emitIntWbAliases(b, lIsub, loop, ISUB, vm, fetchMethod, nextKeyMethod, wbEncBin32Method, wbEncAddSub32Method,
                wbEncBlinded32Method, wbXorField, wbAndField, wbOrField, isa, codeVar, stateVar, tokVar, saccBoxVar, pVar, mVar,
                a0, a1, a2, tmpI0, tmpI1, tmpI2, tmpI3, tmpI4, tmpI5, tmpL0);
        emitIntMbaAliases(b, lImul, loop, IMUL, vm, fetchMethod, nextKeyMethod, saccBoxVar, isa, codeVar, stateVar, tokVar, pVar, mVar, a0, a1, a2, tmpI0, tmpI1, tmpL0, tmpL1);
        emitIntBinOp(b, lIdiv, loop, IDIV, vm, fetchMethod, nextKeyMethod, saccBoxVar, codeVar, stateVar, tokVar, pVar, mVar, a0, a1, a2, tmpL0, tmpL1);
        emitIntBinOp(b, lIrem, loop, IREM, vm, fetchMethod, nextKeyMethod, saccBoxVar, codeVar, stateVar, tokVar, pVar, mVar, a0, a1, a2, tmpL0, tmpL1);
        emitIntWbAliases(b, lIxor, loop, IXOR, vm, fetchMethod, nextKeyMethod, wbEncBin32Method, wbEncAddSub32Method,
                wbEncBlinded32Method, wbXorField, wbAndField, wbOrField, isa, codeVar, stateVar, tokVar, saccBoxVar, pVar, mVar,
                a0, a1, a2, tmpI0, tmpI1, tmpI2, tmpI3, tmpI4, tmpI5, tmpL0);
        emitIntWbAliases(b, lIand, loop, IAND, vm, fetchMethod, nextKeyMethod, wbEncBin32Method, wbEncAddSub32Method,
                wbEncBlinded32Method, wbXorField, wbAndField, wbOrField, isa, codeVar, stateVar, tokVar, saccBoxVar, pVar, mVar,
                a0, a1, a2, tmpI0, tmpI1, tmpI2, tmpI3, tmpI4, tmpI5, tmpL0);
        emitIntWbAliases(b, lIor, loop, IOR, vm, fetchMethod, nextKeyMethod, wbEncBin32Method, wbEncAddSub32Method,
                wbEncBlinded32Method, wbXorField, wbAndField, wbOrField, isa, codeVar, stateVar, tokVar, saccBoxVar, pVar, mVar,
                a0, a1, a2, tmpI0, tmpI1, tmpI2, tmpI3, tmpI4, tmpI5, tmpL0);
        emitIntBinOp(b, lIshl, loop, ISHL, vm, fetchMethod, nextKeyMethod, saccBoxVar, codeVar, stateVar, tokVar, pVar, mVar, a0, a1, a2, tmpL0, tmpL1);
        emitIntBinOp(b, lIshr, loop, ISHR, vm, fetchMethod, nextKeyMethod, saccBoxVar, codeVar, stateVar, tokVar, pVar, mVar, a0, a1, a2, tmpL0, tmpL1);
        emitIntBinOp(b, lIushr, loop, IUSHR, vm, fetchMethod, nextKeyMethod, saccBoxVar, codeVar, stateVar, tokVar, pVar, mVar, a0, a1, a2, tmpL0, tmpL1);

        b.label(lIneg);
        emitFetch(b, vm, fetchMethod, codeVar, stateVar, tokVar, a0);
        emitFetch(b, vm, fetchMethod, codeVar, stateVar, tokVar, a1);
        emitEncodedReadInt(b, pVar, mVar, a1);
        b.ineg();
        emitEncodedStoreInt(b, vm, nextKeyMethod, saccBoxVar, pVar, mVar, stateVar, a0, tmpL0, tmpL1);
        b._goto(loop);

        emitLongWbAliases(b, lLadd, loop, LADD, vm, fetchMethod, wbEncLongStepMethod,
                codeVar, stateVar, tokVar, saccBoxVar, pVar, mVar, a0, a1, a2);
        emitLongWbAliases(b, lLsub, loop, LSUB, vm, fetchMethod, wbEncLongStepMethod,
                codeVar, stateVar, tokVar, saccBoxVar, pVar, mVar, a0, a1, a2);
        emitLongBinOp(b, lLmul, loop, LMUL, false, vm, fetchMethod, nextKeyMethod, saccBoxVar, codeVar, stateVar, tokVar, pVar, mVar, a0, a1, a2, tmpL0, tmpL1);
        emitLongBinOp(b, lLdiv, loop, LDIV, false, vm, fetchMethod, nextKeyMethod, saccBoxVar, codeVar, stateVar, tokVar, pVar, mVar, a0, a1, a2, tmpL0, tmpL1);
        emitLongBinOp(b, lLrem, loop, LREM, false, vm, fetchMethod, nextKeyMethod, saccBoxVar, codeVar, stateVar, tokVar, pVar, mVar, a0, a1, a2, tmpL0, tmpL1);
        emitLongWbAliases(b, lLxor, loop, LXOR, vm, fetchMethod, wbEncLongStepMethod,
                codeVar, stateVar, tokVar, saccBoxVar, pVar, mVar, a0, a1, a2);
        emitLongBinOp(b, lLand, loop, LAND, false, vm, fetchMethod, nextKeyMethod, saccBoxVar, codeVar, stateVar, tokVar, pVar, mVar, a0, a1, a2, tmpL0, tmpL1);
        emitLongBinOp(b, lLor, loop, LOR, false, vm, fetchMethod, nextKeyMethod, saccBoxVar, codeVar, stateVar, tokVar, pVar, mVar, a0, a1, a2, tmpL0, tmpL1);
        emitLongBinOp(b, lLshl, loop, LSHL, true, vm, fetchMethod, nextKeyMethod, saccBoxVar, codeVar, stateVar, tokVar, pVar, mVar, a0, a1, a2, tmpL0, tmpL1);
        emitLongBinOp(b, lLshr, loop, LSHR, true, vm, fetchMethod, nextKeyMethod, saccBoxVar, codeVar, stateVar, tokVar, pVar, mVar, a0, a1, a2, tmpL0, tmpL1);
        emitLongBinOp(b, lLushr, loop, LUSHR, true, vm, fetchMethod, nextKeyMethod, saccBoxVar, codeVar, stateVar, tokVar, pVar, mVar, a0, a1, a2, tmpL0, tmpL1);

        b.label(lLneg);
        emitFetch(b, vm, fetchMethod, codeVar, stateVar, tokVar, a0);
        emitFetch(b, vm, fetchMethod, codeVar, stateVar, tokVar, a1);
        emitEncodedReadLong(b, pVar, mVar, a1);
        b.lneg();
        emitEncodedStoreLong(b, vm, nextKeyMethod, saccBoxVar, pVar, mVar, stateVar, a0, tmpL0, tmpL1);
        b._goto(loop);

        b.label(lLcmp);
        emitFetch(b, vm, fetchMethod, codeVar, stateVar, tokVar, a0);
        emitFetch(b, vm, fetchMethod, codeVar, stateVar, tokVar, a1);
        emitFetch(b, vm, fetchMethod, codeVar, stateVar, tokVar, a2);
        emitEncodedReadLong(b, pVar, mVar, a1);
        emitEncodedReadLong(b, pVar, mVar, a2);
        b.lcmp();
        emitEncodedStoreInt(b, vm, nextKeyMethod, saccBoxVar, pVar, mVar, stateVar, a0, tmpL0, tmpL1);
        b._goto(loop);

        emitFusedWbIntOp(b, lFusedIaddIxor, loop, IADD, IXOR, vm, fetchMethod, nextKeyMethod, wbEncBin32Method,
                wbEncAddSub32Method, wbXorField, isa, codeVar, stateVar, tokVar, saccBoxVar, pVar, mVar,
                a0, a1, a2, a3, a4, a5, tmpI0, tmpL0);
        emitFusedIntOp(b, lFusedImulIadd, loop, IMUL, 1, IADD, 2, vm, fetchMethod, nextKeyMethod, saccBoxVar, isa, codeVar, stateVar, tokVar, pVar, mVar, a0, a1, a2, a3, a4, a5, tmpI0, tmpI1, tmpL0, tmpL1);
        emitFusedWbIntOp(b, lFusedIxorIadd, loop, IXOR, IADD, vm, fetchMethod, nextKeyMethod, wbEncBin32Method,
                wbEncAddSub32Method, wbXorField, isa, codeVar, stateVar, tokVar, saccBoxVar, pVar, mVar,
                a0, a1, a2, a3, a4, a5, tmpI0, tmpL0);

        b.label(lConv);
        emitFetch(b, vm, fetchMethod, codeVar, stateVar, tokVar, a0);
        emitFetch(b, vm, fetchMethod, codeVar, stateVar, tokVar, a1);
        emitFetch(b, vm, fetchMethod, codeVar, stateVar, tokVar, a2);
        b._var(ILOAD, a0);
        emitEncodedReadLong(b, pVar, mVar, a2);
        b.method(INVOKESTATIC, vm.name(), convMethod.name(), convMethod.desc());
        emitEncodedStoreLong(b, vm, nextKeyMethod, saccBoxVar, pVar, mVar, stateVar, a1, tmpL0, tmpL1);
        b._goto(loop);

        b.label(lNewArr);
        emitFetch(b, vm, fetchMethod, codeVar, stateVar, tokVar, a0);
        emitFetch(b, vm, fetchMethod, codeVar, stateVar, tokVar, a1);
        emitFetch(b, vm, fetchMethod, codeVar, stateVar, tokVar, a2);
        b._var(ALOAD, rVar)._var(ILOAD, a1)._var(ILOAD, a0);
        emitEncodedReadInt(b, pVar, mVar, a2);
        b.method(INVOKESTATIC, vm.name(), newPrimArr.name(), newPrimArr.desc())
                .aastore()._goto(loop);

        b.label(lANewArr);
        emitFetch(b, vm, fetchMethod, codeVar, stateVar, tokVar, a0);
        emitFetch(b, vm, fetchMethod, codeVar, stateVar, tokVar, a1);
        emitFetch(b, vm, fetchMethod, codeVar, stateVar, tokVar, a2);
        b._var(ALOAD, rVar)._var(ILOAD, a1)._var(ALOAD, lookupVar)._var(ILOAD, a0);
        emitEncodedReadInt(b, pVar, mVar, a2);
        b.method(INVOKESTATIC, vm.name(), newObjArr.name(), newObjArr.desc())
                .aastore()._goto(loop);

        b.label(lArrLen);
        emitFetch(b, vm, fetchMethod, codeVar, stateVar, tokVar, a0);
        emitFetch(b, vm, fetchMethod, codeVar, stateVar, tokVar, a1);
        b._var(ALOAD, rVar)._var(ILOAD, a1).aaload()
                .method(INVOKESTATIC, "java/lang/reflect/Array", "getLength", "(Ljava/lang/Object;)I");
        emitEncodedStoreInt(b, vm, nextKeyMethod, saccBoxVar, pVar, mVar, stateVar, a0, tmpL0, tmpL1);
        b._goto(loop);

        b.label(lPALoad);
        emitFetch(b, vm, fetchMethod, codeVar, stateVar, tokVar, a0);
        emitFetch(b, vm, fetchMethod, codeVar, stateVar, tokVar, a1);
        emitFetch(b, vm, fetchMethod, codeVar, stateVar, tokVar, a2);
        emitFetch(b, vm, fetchMethod, codeVar, stateVar, tokVar, a3);
        b._var(ILOAD, a0)._var(ALOAD, rVar)._var(ILOAD, a2).aaload();
        emitEncodedReadInt(b, pVar, mVar, a3);
        b.method(INVOKESTATIC, vm.name(), primLoad.name(), primLoad.desc());
        emitEncodedStoreLong(b, vm, nextKeyMethod, saccBoxVar, pVar, mVar, stateVar, a1, tmpL0, tmpL1);
        b._goto(loop);

        b.label(lPAStore);
        emitFetch(b, vm, fetchMethod, codeVar, stateVar, tokVar, a0);
        emitFetch(b, vm, fetchMethod, codeVar, stateVar, tokVar, a1);
        emitFetch(b, vm, fetchMethod, codeVar, stateVar, tokVar, a2);
        emitFetch(b, vm, fetchMethod, codeVar, stateVar, tokVar, a3);
        b._var(ILOAD, a0)._var(ALOAD, rVar)._var(ILOAD, a1).aaload();
        emitEncodedReadInt(b, pVar, mVar, a2);
        emitEncodedReadLong(b, pVar, mVar, a3);
        b.method(INVOKESTATIC, vm.name(), primStore.name(), primStore.desc())
                ._goto(loop);

        b.label(lAALoad);
        emitFetch(b, vm, fetchMethod, codeVar, stateVar, tokVar, a0);
        emitFetch(b, vm, fetchMethod, codeVar, stateVar, tokVar, a1);
        emitFetch(b, vm, fetchMethod, codeVar, stateVar, tokVar, a2);
        b._var(ALOAD, rVar)._var(ILOAD, a0)
                ._var(ALOAD, rVar)._var(ILOAD, a1).aaload().type(CHECKCAST, "[Ljava/lang/Object;");
        emitEncodedReadInt(b, pVar, mVar, a2);
        b.aaload().aastore()._goto(loop);

        b.label(lAAStore);
        emitFetch(b, vm, fetchMethod, codeVar, stateVar, tokVar, a0);
        emitFetch(b, vm, fetchMethod, codeVar, stateVar, tokVar, a1);
        emitFetch(b, vm, fetchMethod, codeVar, stateVar, tokVar, a2);
        b._var(ALOAD, rVar)._var(ILOAD, a0).aaload().type(CHECKCAST, "[Ljava/lang/Object;");
        emitEncodedReadInt(b, pVar, mVar, a1);
        b._var(ALOAD, rVar)._var(ILOAD, a2).aaload()
                .aastore()._goto(loop);

        b.label(lRekey);
        emitFetch(b, vm, fetchMethod, codeVar, stateVar, tokVar, a0);
        b._var(ALOAD, stateVar)._int(1)._var(ILOAD, a0).iastore()._goto(loop);

        b.label(lJmp);
        emitFetch(b, vm, fetchMethod, codeVar, stateVar, tokVar, a0);
        emitFetch(b, vm, fetchMethod, codeVar, stateVar, tokVar, a1);
        b._var(ALOAD, stateVar)._int(0)._var(ILOAD, a0).iastore()
                ._var(ALOAD, stateVar)._int(1)._var(ILOAD, a1).iastore()
                ._goto(loop);

        b.label(lBr1);
        emitFetch(b, vm, fetchMethod, codeVar, stateVar, tokVar, a0);
        emitFetch(b, vm, fetchMethod, codeVar, stateVar, tokVar, a1);
        emitFetch(b, vm, fetchMethod, codeVar, stateVar, tokVar, a2);
        emitFetch(b, vm, fetchMethod, codeVar, stateVar, tokVar, a3);
        b._var(ILOAD, a0);
        emitEncodedReadInt(b, pVar, mVar, a1);
        b.method(INVOKESTATIC, vm.name(), cmp1Method.name(), cmp1Method.desc())
                .jump(IFEQ, loop)
                ._var(ALOAD, stateVar)._int(0)._var(ILOAD, a2).iastore()
                ._var(ALOAD, stateVar)._int(1)._var(ILOAD, a3).iastore()
                ._goto(loop);

        b.label(lBr2);
        emitFetch(b, vm, fetchMethod, codeVar, stateVar, tokVar, a0);
        emitFetch(b, vm, fetchMethod, codeVar, stateVar, tokVar, a1);
        emitFetch(b, vm, fetchMethod, codeVar, stateVar, tokVar, a2);
        emitFetch(b, vm, fetchMethod, codeVar, stateVar, tokVar, a3);
        emitFetch(b, vm, fetchMethod, codeVar, stateVar, tokVar, a4);
        b._var(ILOAD, a0);
        emitEncodedReadInt(b, pVar, mVar, a1);
        emitEncodedReadInt(b, pVar, mVar, a2);
        b.method(INVOKESTATIC, vm.name(), cmp2Method.name(), cmp2Method.desc())
                .jump(IFEQ, loop)
                ._var(ALOAD, stateVar)._int(0)._var(ILOAD, a3).iastore()
                ._var(ALOAD, stateVar)._int(1)._var(ILOAD, a4).iastore()
                ._goto(loop);

        var bnNonNull = new LabelNode();
        var bnTake = new LabelNode();
        b.label(lBrNull);
        emitFetch(b, vm, fetchMethod, codeVar, stateVar, tokVar, a0);
        emitFetch(b, vm, fetchMethod, codeVar, stateVar, tokVar, a1);
        emitFetch(b, vm, fetchMethod, codeVar, stateVar, tokVar, a2);
        emitFetch(b, vm, fetchMethod, codeVar, stateVar, tokVar, a3);
        b._var(ILOAD, a0).jump(IFNE, bnNonNull)
                ._var(ALOAD, rVar)._var(ILOAD, a1).aaload().jump(IFNULL, bnTake)._goto(loop)
                .label(bnNonNull)
                ._var(ALOAD, rVar)._var(ILOAD, a1).aaload().jump(IFNONNULL, bnTake)._goto(loop)
                .label(bnTake)
                ._var(ALOAD, stateVar)._int(0)._var(ILOAD, a2).iastore()
                ._var(ALOAD, stateVar)._int(1)._var(ILOAD, a3).iastore()
                ._goto(loop);

        var brNe = new LabelNode();
        var brTake = new LabelNode();
        b.label(lBrRef);
        emitFetch(b, vm, fetchMethod, codeVar, stateVar, tokVar, a0);
        emitFetch(b, vm, fetchMethod, codeVar, stateVar, tokVar, a1);
        emitFetch(b, vm, fetchMethod, codeVar, stateVar, tokVar, a2);
        emitFetch(b, vm, fetchMethod, codeVar, stateVar, tokVar, a3);
        emitFetch(b, vm, fetchMethod, codeVar, stateVar, tokVar, a4);
        b._var(ILOAD, a0).jump(IFNE, brNe)
                ._var(ALOAD, rVar)._var(ILOAD, a1).aaload()
                ._var(ALOAD, rVar)._var(ILOAD, a2).aaload()
                .jump(IF_ACMPEQ, brTake)._goto(loop)
                .label(brNe)
                ._var(ALOAD, rVar)._var(ILOAD, a1).aaload()
                ._var(ALOAD, rVar)._var(ILOAD, a2).aaload()
                .jump(IF_ACMPNE, brTake)._goto(loop)
                .label(brTake)
                ._var(ALOAD, stateVar)._int(0)._var(ILOAD, a3).iastore()
                ._var(ALOAD, stateVar)._int(1)._var(ILOAD, a4).iastore()
                ._goto(loop);

        var swLoop = new LabelNode();
        var swNotFound = new LabelNode();
        var swNext = new LabelNode();
        b.label(lSwitch);
        emitFetch(b, vm, fetchMethod, codeVar, stateVar, tokVar, a0);
        emitFetch(b, vm, fetchMethod, codeVar, stateVar, tokVar, a1);
        emitEncodedReadInt(b, pVar, mVar, a0);
        b._var(ISTORE, swKeyVar)
                .field(GETSTATIC, vm.name(), swField.name(), swField.desc())
                ._var(ILOAD, a1).aaload()._var(ASTORE, swArrVar)
                ._int(2)._var(ISTORE, swIdxVar)
                .label(swLoop)
                ._var(ILOAD, swIdxVar)._var(ALOAD, swArrVar).arraylength().jump(IF_ICMPGE, swNotFound)
                ._var(ALOAD, swArrVar)._var(ILOAD, swIdxVar).iaload()
                ._var(ILOAD, swKeyVar).jump(IF_ICMPNE, swNext)
                ._var(ALOAD, stateVar)._int(0)._var(ALOAD, swArrVar)._var(ILOAD, swIdxVar)._int(1).iadd().iaload().iastore()
                ._var(ALOAD, stateVar)._int(1)._var(ALOAD, swArrVar)._var(ILOAD, swIdxVar)._int(2).iadd().iaload().iastore()
                ._goto(loop)
                .label(swNext)
                .iinc(swIdxVar, 3)
                ._goto(swLoop)
                .label(swNotFound)
                ._var(ALOAD, stateVar)._int(0)._var(ALOAD, swArrVar)._int(0).iaload().iastore()
                ._var(ALOAD, stateVar)._int(1)._var(ALOAD, swArrVar)._int(1).iaload().iastore()
                ._goto(loop);

        b.label(lCast);
        emitFetch(b, vm, fetchMethod, codeVar, stateVar, tokVar, a0);
        emitFetch(b, vm, fetchMethod, codeVar, stateVar, tokVar, a1);
        b._var(ALOAD, rVar)._var(ILOAD, a0)
                ._var(ALOAD, lookupVar)._var(ILOAD, a1)
                .method(INVOKESTATIC, vm.name(), loadCls.name(), loadCls.desc())
                ._var(ALOAD, rVar)._var(ILOAD, a0).aaload()
                .method(INVOKEVIRTUAL, "java/lang/Class", "cast", "(Ljava/lang/Object;)Ljava/lang/Object;")
                .aastore()._goto(loop);

        b.label(lInstOf);
        emitFetch(b, vm, fetchMethod, codeVar, stateVar, tokVar, a0);
        emitFetch(b, vm, fetchMethod, codeVar, stateVar, tokVar, a1);
        emitFetch(b, vm, fetchMethod, codeVar, stateVar, tokVar, a2);
        b._var(ALOAD, lookupVar)._var(ILOAD, a2)
                .method(INVOKESTATIC, vm.name(), loadCls.name(), loadCls.desc())
                ._var(ALOAD, rVar)._var(ILOAD, a1).aaload()
                .method(INVOKEVIRTUAL, "java/lang/Class", "isInstance", "(Ljava/lang/Object;)Z");
        emitEncodedStoreInt(b, vm, nextKeyMethod, saccBoxVar, pVar, mVar, stateVar, a0, tmpL0, tmpL1);
        b._goto(loop);

        b.label(lCall);
        emitFetch(b, vm, fetchMethod, codeVar, stateVar, tokVar, a0);
        emitFetch(b, vm, fetchMethod, codeVar, stateVar, tokVar, a1);
        emitFetch(b, vm, fetchMethod, codeVar, stateVar, tokVar, a2);
        b._var(ALOAD, lookupVar)
                ._var(ILOAD, a0)
                ._var(ALOAD, pVar)
                ._var(ALOAD, mVar)
                ._var(ALOAD, rVar)
                ._var(ILOAD, a1)
                ._var(ILOAD, a2)
                .method(INVOKESTATIC, vm.name(), invokeMem.name(), invokeMem.desc())
                ._goto(loop);

        b.label(lRetV);
        emitReleasePool(b, pooledVar, busyVar);
        b._null()._areturn();

        b.label(lRetP);
        emitFetch(b, vm, fetchMethod, codeVar, stateVar, tokVar, a0);
        emitEncodedReadLong(b, pVar, mVar, a0);
        b._var(LSTORE, tmpL0);
        emitReleasePool(b, pooledVar, busyVar);
        b._var(LLOAD, tmpL0)
                .method(INVOKESTATIC, "java/lang/Long", "valueOf", "(J)Ljava/lang/Long;")
                ._areturn();

        b.label(lRetR);
        emitFetch(b, vm, fetchMethod, codeVar, stateVar, tokVar, a0);
        b._var(ALOAD, rVar)._var(ILOAD, a0).aaload()._var(ASTORE, retObjVar);
        emitReleasePool(b, pooledVar, busyVar);
        b._var(ALOAD, retObjVar)._areturn();

        b.label(lThrow);
        emitFetch(b, vm, fetchMethod, codeVar, stateVar, tokVar, a0);
        b._var(ALOAD, rVar)._var(ILOAD, a0).aaload()
                .type(CHECKCAST, "java/lang/Throwable")
                .method(INVOKESTATIC, vm.name(), rethrowMethod.name(), rethrowMethod.desc())
                .athrow();

        b.label(trapLbl);
        emitFetch(b, vm, fetchMethod, codeVar, stateVar, tokVar, a0);
        b._var(ALOAD, stateVar)._int(1)
                ._var(ALOAD, stateVar)._int(1).iaload()
                ._var(ILOAD, a0).ixor()
                ._int(isa.rkMul).imul()
                .iastore()
                ._goto(dflt);

        b.label(dflt)
                .type(NEW, "java/lang/IllegalStateException")
                .dup()
                .method(INVOKESPECIAL, "java/lang/IllegalStateException", "<init>", "()V")
                .athrow()
                .label(tryEnd)
                .label(catchLbl)
                ._var(ASTORE, retObjVar);
        emitReleasePool(b, pooledVar, busyVar);
        b._var(ALOAD, retObjVar).athrow();

        return exec;
    }

    private static void emitReleasePool(InsnBuilder b, int pooledVar, int busyVar) {
        var skip = new LabelNode();
        b._var(ILOAD, pooledVar).jump(IFEQ, skip)
                ._var(ALOAD, busyVar)._int(0)
                ._var(ALOAD, busyVar)._int(0).iaload()._int(1).isub()
                .iastore()
                .label(skip);
    }

    private static LabelNode mapSingle(Map<Integer, LabelNode> cases, int op) {
        var lbl = new LabelNode();
        cases.put(op, lbl);
        return lbl;
    }

    private static LabelNode mapAliases(Map<Integer, LabelNode> cases, int[] ops) {
        var lbl = new LabelNode();
        for (int op : ops) {
            cases.put(op, lbl);
        }
        return lbl;
    }

    private static LabelNode[] mapDistinctAliases(Map<Integer, LabelNode> cases, int[] ops) {
        var lbls = new LabelNode[ops.length];
        for (int i = 0; i < ops.length; i++) {
            lbls[i] = new LabelNode();
            cases.put(ops[i], lbls[i]);
        }
        return lbls;
    }

    private static void emitFetch(
            InsnBuilder b,
            JClass vm,
            JMethod fetchMethod,
            int codeVar,
            int stateVar,
            int tokVar,
            int dstLocal
    ) {
        b._var(ALOAD, codeVar)
                ._var(ALOAD, stateVar)
                ._var(ILOAD, tokVar)
                .method(INVOKESTATIC, vm.name(), fetchMethod.name(), fetchMethod.desc())
                ._var(ISTORE, dstLocal);
    }

    private static void emitEncodedReadLong(InsnBuilder b, int pVar, int mVar, int slotVar) {
        b._var(ALOAD, pVar)._var(ILOAD, slotVar).laload()
                ._var(ALOAD, mVar)._var(ILOAD, slotVar).laload()
                .lxor();
    }

    private static void emitEncodedReadInt(InsnBuilder b, int pVar, int mVar, int slotVar) {
        emitEncodedReadLong(b, pVar, mVar, slotVar);
        b.l2i();
    }

    private static void emitEncodedStoreLong(
            InsnBuilder b,
            JClass vm,
            JMethod nextKeyMethod,
            int saccBoxVar,
            int pVar,
            int mVar,
            int stateVar,
            int dstVar,
            int tmpL0,
            int tmpL1
    ) {
        b._var(LSTORE, tmpL0)
                ._var(ALOAD, saccBoxVar)
                ._var(ALOAD, stateVar)
                ._var(ILOAD, dstVar)
                .method(INVOKESTATIC, vm.name(), nextKeyMethod.name(), nextKeyMethod.desc())
                ._var(LSTORE, tmpL1)
                ._var(ALOAD, mVar)._var(ILOAD, dstVar)._var(LLOAD, tmpL1).lastore()
                ._var(ALOAD, pVar)._var(ILOAD, dstVar)._var(LLOAD, tmpL0)._var(LLOAD, tmpL1).lxor().lastore();
    }

    private static void emitEncodedStoreInt(
            InsnBuilder b,
            JClass vm,
            JMethod nextKeyMethod,
            int saccBoxVar,
            int pVar,
            int mVar,
            int stateVar,
            int dstVar,
            int tmpL0,
            int tmpL1
    ) {
        b.i2l();
        emitEncodedStoreLong(b, vm, nextKeyMethod, saccBoxVar, pVar, mVar, stateVar, dstVar, tmpL0, tmpL1);
    }

    private static void emitEncodedStoreIntRaw(
            InsnBuilder b,
            int pVar,
            int mVar,
            int dstVar,
            int encIntVar,
            int keyLongVar
    ) {
        b._var(ALOAD, mVar)._var(ILOAD, dstVar)._var(LLOAD, keyLongVar).lastore()
                ._var(ALOAD, pVar)._var(ILOAD, dstVar)
                ._var(LLOAD, keyLongVar)._long(0xFFFFFFFF00000000L).land()
                ._var(ILOAD, encIntVar).i2l()._long(0xFFFFFFFFL).land()
                .lor()
                .lastore();
    }

    private static void emitWbIntCall(
            InsnBuilder b,
            int jvmOp,
            JClass vm,
            JMethod wbEncBin32Method,
            JMethod wbEncAddSub32Method,
            JField wbXorField,
            JField wbAndField,
            JField wbOrField,
            VmIsa isa,
            int eaVar,
            int kaVar,
            int ebVar,
            int kbVar,
            int knVar
    ) {
        if (jvmOp == IADD || jvmOp == ISUB) {
            b._var(ILOAD, eaVar)._var(ILOAD, kaVar)
                    ._var(ILOAD, ebVar)._var(ILOAD, kbVar)
                    ._var(ILOAD, knVar)._int(jvmOp == ISUB ? 1 : 0)
                    .method(INVOKESTATIC, vm.name(), wbEncAddSub32Method.name(), wbEncAddSub32Method.desc());
        } else {
            JField tbl = jvmOp == IXOR ? wbXorField : (jvmOp == IAND ? wbAndField : wbOrField);
            int om = jvmOp == IXOR ? isa.wbOmXor : (jvmOp == IAND ? isa.wbOmAnd : isa.wbOmOr);
            b.field(GETSTATIC, vm.name(), tbl.name(), tbl.desc())
                    ._int(om)
                    ._var(ILOAD, eaVar)._var(ILOAD, kaVar)
                    ._var(ILOAD, ebVar)._var(ILOAD, kbVar)
                    ._var(ILOAD, knVar)
                    .method(INVOKESTATIC, vm.name(), wbEncBin32Method.name(), wbEncBin32Method.desc());
        }
    }

    private static void emitIntWbAliases(
            InsnBuilder b,
            LabelNode[] lbls,
            LabelNode loop,
            int jvmOp,
            JClass vm,
            JMethod fetchMethod,
            JMethod nextKeyMethod,
            JMethod wbEncBin32Method,
            JMethod wbEncAddSub32Method,
            JMethod wbEncBlinded32Method,
            JField wbXorField,
            JField wbAndField,
            JField wbOrField,
            VmIsa isa,
            int codeVar,
            int stateVar,
            int tokVar,
            int saccBoxVar,
            int pVar,
            int mVar,
            int a0,
            int a1,
            int a2,
            int eaVar,
            int kaVar,
            int ebVar,
            int kbVar,
            int kmVar,
            int emVar,
            int nkVar
    ) {
        int mode = switch (jvmOp) {
            case IADD -> 0;
            case ISUB -> 1;
            case IXOR -> 2;
            case IAND -> 3;
            default -> 4;
        };
        for (int i = 0; i < lbls.length; i++) {
            b.label(lbls[i]);
            emitFetch(b, vm, fetchMethod, codeVar, stateVar, tokVar, a0);
            emitFetch(b, vm, fetchMethod, codeVar, stateVar, tokVar, a1);
            emitFetch(b, vm, fetchMethod, codeVar, stateVar, tokVar, a2);
            boolean swap = (i == 1 && (jvmOp == IADD || jvmOp == IXOR || jvmOp == IAND || jvmOp == IOR));
            b._var(ALOAD, saccBoxVar)._var(ALOAD, stateVar)._var(ALOAD, pVar)._var(ALOAD, mVar)
                    ._var(ILOAD, a0)
                    ._var(ILOAD, swap ? a2 : a1)
                    ._var(ILOAD, swap ? a1 : a2)
                    ._int(mode)
                    .method(INVOKESTATIC, vm.name(), wbEncBlinded32Method.name(), wbEncBlinded32Method.desc())
                    ._goto(loop);
        }
    }

    private static void emitLongWbAliases(
            InsnBuilder b,
            LabelNode[] lbls,
            LabelNode loop,
            int jvmOp,
            JClass vm,
            JMethod fetchMethod,
            JMethod wbEncLongStepMethod,
            int codeVar,
            int stateVar,
            int tokVar,
            int saccBoxVar,
            int pVar,
            int mVar,
            int a0,
            int a1,
            int a2
    ) {
        int mode = (jvmOp == LXOR) ? 2 : (jvmOp == LSUB ? 1 : 0);
        for (int i = 0; i < lbls.length; i++) {
            b.label(lbls[i]);
            emitFetch(b, vm, fetchMethod, codeVar, stateVar, tokVar, a0);
            emitFetch(b, vm, fetchMethod, codeVar, stateVar, tokVar, a1);
            emitFetch(b, vm, fetchMethod, codeVar, stateVar, tokVar, a2);
            boolean swap = (i == 1 && (jvmOp == LADD || jvmOp == LXOR));
            int first = swap ? a2 : a1;
            int second = swap ? a1 : a2;
            b._var(ALOAD, saccBoxVar)._var(ALOAD, stateVar)._var(ALOAD, pVar)._var(ALOAD, mVar)
                    ._var(ILOAD, a0)._var(ILOAD, first)._var(ILOAD, second)._int(i * 7)._int(mode)
                    .method(INVOKESTATIC, vm.name(), wbEncLongStepMethod.name(), wbEncLongStepMethod.desc())
                    ._goto(loop);
        }
    }

    private static void emitFusedWbIntOp(
            InsnBuilder b,
            LabelNode lbl,
            LabelNode loop,
            int opA,
            int opB,
            JClass vm,
            JMethod fetchMethod,
            JMethod nextKeyMethod,
            JMethod wbEncBin32Method,
            JMethod wbEncAddSub32Method,
            JField wbXorField,
            VmIsa isa,
            int codeVar,
            int stateVar,
            int tokVar,
            int saccBoxVar,
            int pVar,
            int mVar,
            int a0,
            int a1,
            int a2,
            int a3,
            int a4,
            int a5,
            int erVar,
            int nkVar
    ) {
        b.label(lbl);
        emitFetch(b, vm, fetchMethod, codeVar, stateVar, tokVar, a0);
        emitFetch(b, vm, fetchMethod, codeVar, stateVar, tokVar, a1);
        emitFetch(b, vm, fetchMethod, codeVar, stateVar, tokVar, a2);
        emitFetch(b, vm, fetchMethod, codeVar, stateVar, tokVar, a3);
        emitFetch(b, vm, fetchMethod, codeVar, stateVar, tokVar, a4);
        emitFetch(b, vm, fetchMethod, codeVar, stateVar, tokVar, a5);

        b._var(ALOAD, saccBoxVar)._var(ALOAD, stateVar)._var(ILOAD, a0)
                .method(INVOKESTATIC, vm.name(), nextKeyMethod.name(), nextKeyMethod.desc())
                ._var(LSTORE, nkVar);
        if (opA == IADD) {
            b._var(ALOAD, pVar)._var(ILOAD, a1).laload().l2i()
                    ._var(ALOAD, mVar)._var(ILOAD, a1).laload().l2i()
                    ._var(ALOAD, pVar)._var(ILOAD, a2).laload().l2i()
                    ._var(ALOAD, mVar)._var(ILOAD, a2).laload().l2i()
                    ._var(LLOAD, nkVar).l2i()._int(0)
                    .method(INVOKESTATIC, vm.name(), wbEncAddSub32Method.name(), wbEncAddSub32Method.desc());
        } else {
            b.field(GETSTATIC, vm.name(), wbXorField.name(), wbXorField.desc())._int(isa.wbOmXor)
                    ._var(ALOAD, pVar)._var(ILOAD, a1).laload().l2i()
                    ._var(ALOAD, mVar)._var(ILOAD, a1).laload().l2i()
                    ._var(ALOAD, pVar)._var(ILOAD, a2).laload().l2i()
                    ._var(ALOAD, mVar)._var(ILOAD, a2).laload().l2i()
                    ._var(LLOAD, nkVar).l2i()
                    .method(INVOKESTATIC, vm.name(), wbEncBin32Method.name(), wbEncBin32Method.desc());
        }
        b._var(ISTORE, erVar);
        emitEncodedStoreIntRaw(b, pVar, mVar, a0, erVar, nkVar);

        b._var(ALOAD, saccBoxVar)._var(ALOAD, stateVar)._var(ILOAD, a3)
                .method(INVOKESTATIC, vm.name(), nextKeyMethod.name(), nextKeyMethod.desc())
                ._var(LSTORE, nkVar);
        if (opB == IADD) {
            b._var(ALOAD, pVar)._var(ILOAD, a4).laload().l2i()
                    ._var(ALOAD, mVar)._var(ILOAD, a4).laload().l2i()
                    ._var(ALOAD, pVar)._var(ILOAD, a5).laload().l2i()
                    ._var(ALOAD, mVar)._var(ILOAD, a5).laload().l2i()
                    ._var(LLOAD, nkVar).l2i()._int(0)
                    .method(INVOKESTATIC, vm.name(), wbEncAddSub32Method.name(), wbEncAddSub32Method.desc());
        } else {
            b.field(GETSTATIC, vm.name(), wbXorField.name(), wbXorField.desc())._int(isa.wbOmXor)
                    ._var(ALOAD, pVar)._var(ILOAD, a4).laload().l2i()
                    ._var(ALOAD, mVar)._var(ILOAD, a4).laload().l2i()
                    ._var(ALOAD, pVar)._var(ILOAD, a5).laload().l2i()
                    ._var(ALOAD, mVar)._var(ILOAD, a5).laload().l2i()
                    ._var(LLOAD, nkVar).l2i()
                    .method(INVOKESTATIC, vm.name(), wbEncBin32Method.name(), wbEncBin32Method.desc());
        }
        b._var(ISTORE, erVar);
        emitEncodedStoreIntRaw(b, pVar, mVar, a3, erVar, nkVar);
        b._goto(loop);
    }

    private static void emitIntMbaCore(InsnBuilder b, int jvmOp, int variant, VmIsa isa, int xVar, int yVar) {
        switch (jvmOp) {
            case IADD -> {
                switch (variant % 3) {
                    case 0 -> b._var(ILOAD, xVar)._var(ILOAD, yVar).ixor()
                            ._var(ILOAD, xVar)._var(ILOAD, yVar).iand()._int(1).ishl().iadd();
                    case 1 -> b._var(ILOAD, xVar)._var(ILOAD, yVar).ior()
                            ._var(ILOAD, xVar)._var(ILOAD, yVar).iand().iadd();
                    default -> b._var(ILOAD, xVar)._var(ILOAD, yVar).ior()._int(1).ishl()
                            ._var(ILOAD, xVar)._var(ILOAD, yVar).ixor().isub();
                }
            }
            case ISUB -> {
                switch (variant % 3) {
                    case 0 -> b._var(ILOAD, xVar)._var(ILOAD, yVar).ixor()
                            ._var(ILOAD, xVar)._int(-1).ixor()._var(ILOAD, yVar).iand()._int(1).ishl().isub();
                    case 1 -> b._var(ILOAD, xVar)._var(ILOAD, yVar)._int(-1).ixor().ixor()
                            ._var(ILOAD, xVar)._var(ILOAD, yVar)._int(-1).ixor().iand()._int(1).ishl().iadd()
                            ._int(1).iadd();
                    default -> b._var(ILOAD, xVar)._var(ILOAD, yVar)._int(-1).ixor().iand()._int(1).ishl()
                            ._var(ILOAD, xVar)._var(ILOAD, yVar).ixor().isub();
                }
            }
            case IMUL -> {
                switch (variant % 3) {
                    case 0 -> b._var(ILOAD, xVar)._var(ILOAD, yVar).imul();
                    case 1 -> b._var(ILOAD, xVar)._int(isa.imulBlindA).iadd()._var(ILOAD, yVar).imul()
                            ._int(isa.imulBlindA)._var(ILOAD, yVar).imul().isub();
                    default -> b._var(ILOAD, xVar)._int(isa.imulBlindA).iadd()
                            ._var(ILOAD, yVar)._int(isa.imulBlindB).iadd().imul()
                            ._int(isa.imulBlindA)._var(ILOAD, yVar).imul().isub()
                            ._int(isa.imulBlindB)._var(ILOAD, xVar).imul().isub()
                            ._int(isa.imulBlindA * isa.imulBlindB).isub();
                }
            }
            case IXOR -> {
                switch (variant % 3) {
                    case 0 -> b._var(ILOAD, xVar)._var(ILOAD, yVar).ior()
                            ._var(ILOAD, xVar)._var(ILOAD, yVar).iand().isub();
                    case 1 -> b._var(ILOAD, xVar)._var(ILOAD, yVar).iadd()
                            ._var(ILOAD, xVar)._var(ILOAD, yVar).iand()._int(1).ishl().isub();
                    default -> b._var(ILOAD, xVar)._var(ILOAD, yVar).ior()
                            ._var(ILOAD, xVar)._var(ILOAD, yVar).iand()._int(-1).ixor().iand();
                }
            }
            case IAND -> {
                switch (variant % 3) {
                    case 0 -> b._var(ILOAD, xVar)._var(ILOAD, yVar).iadd()
                            ._var(ILOAD, xVar)._var(ILOAD, yVar).ior().isub();
                    case 1 -> b._var(ILOAD, xVar)._int(-1).ixor()
                            ._var(ILOAD, yVar)._int(-1).ixor().ior()._int(-1).ixor();
                    default -> b._var(ILOAD, xVar)._var(ILOAD, yVar).ior()
                            ._var(ILOAD, xVar)._var(ILOAD, yVar).ixor().isub();
                }
            }
            case IOR -> {
                switch (variant % 3) {
                    case 0 -> b._var(ILOAD, xVar)._var(ILOAD, yVar).ixor()
                            ._var(ILOAD, xVar)._var(ILOAD, yVar).iand().iadd();
                    case 1 -> b._var(ILOAD, xVar)._int(-1).ixor()
                            ._var(ILOAD, yVar)._int(-1).ixor().iand()._int(-1).ixor();
                    default -> b._var(ILOAD, xVar)._var(ILOAD, yVar).iadd()
                            ._var(ILOAD, xVar)._var(ILOAD, yVar).iand().isub();
                }
            }
            default -> b._var(ILOAD, xVar)._var(ILOAD, yVar).add(new InsnNode(jvmOp));
        }
    }

    private static void emitIntMbaAliases(
            InsnBuilder b,
            LabelNode[] lbls,
            LabelNode loop,
            int jvmOp,
            JClass vm,
            JMethod fetchMethod,
            JMethod nextKeyMethod,
            int saccBoxVar,
            VmIsa isa,
            int codeVar,
            int stateVar,
            int tokVar,
            int pVar,
            int mVar,
            int a0,
            int a1,
            int a2,
            int tmpI0,
            int tmpI1,
            int tmpL0,
            int tmpL1
    ) {
        for (int i = 0; i < lbls.length; i++) {
            b.label(lbls[i]);
            emitFetch(b, vm, fetchMethod, codeVar, stateVar, tokVar, a0);
            emitFetch(b, vm, fetchMethod, codeVar, stateVar, tokVar, a1);
            emitFetch(b, vm, fetchMethod, codeVar, stateVar, tokVar, a2);
            emitEncodedReadInt(b, pVar, mVar, a1);
            b._var(ISTORE, tmpI0);
            emitEncodedReadInt(b, pVar, mVar, a2);
            b._var(ISTORE, tmpI1);
            emitIntMbaCore(b, jvmOp, i, isa, tmpI0, tmpI1);
            emitEncodedStoreInt(b, vm, nextKeyMethod, saccBoxVar, pVar, mVar, stateVar, a0, tmpL0, tmpL1);
            b._goto(loop);
        }
    }

    private static void emitFusedIntOp(
            InsnBuilder b,
            LabelNode lbl,
            LabelNode loop,
            int opA,
            int varA,
            int opB,
            int varB,
            JClass vm,
            JMethod fetchMethod,
            JMethod nextKeyMethod,
            int saccBoxVar,
            VmIsa isa,
            int codeVar,
            int stateVar,
            int tokVar,
            int pVar,
            int mVar,
            int a0,
            int a1,
            int a2,
            int a3,
            int a4,
            int a5,
            int tmpI0,
            int tmpI1,
            int tmpL0,
            int tmpL1
    ) {
        b.label(lbl);
        emitFetch(b, vm, fetchMethod, codeVar, stateVar, tokVar, a0);
        emitFetch(b, vm, fetchMethod, codeVar, stateVar, tokVar, a1);
        emitFetch(b, vm, fetchMethod, codeVar, stateVar, tokVar, a2);
        emitFetch(b, vm, fetchMethod, codeVar, stateVar, tokVar, a3);
        emitFetch(b, vm, fetchMethod, codeVar, stateVar, tokVar, a4);
        emitFetch(b, vm, fetchMethod, codeVar, stateVar, tokVar, a5);

        emitEncodedReadInt(b, pVar, mVar, a1);
        b._var(ISTORE, tmpI0);
        emitEncodedReadInt(b, pVar, mVar, a2);
        b._var(ISTORE, tmpI1);
        emitIntMbaCore(b, opA, varA, isa, tmpI0, tmpI1);
        emitEncodedStoreInt(b, vm, nextKeyMethod, saccBoxVar, pVar, mVar, stateVar, a0, tmpL0, tmpL1);

        emitEncodedReadInt(b, pVar, mVar, a4);
        b._var(ISTORE, tmpI0);
        emitEncodedReadInt(b, pVar, mVar, a5);
        b._var(ISTORE, tmpI1);
        emitIntMbaCore(b, opB, varB, isa, tmpI0, tmpI1);
        emitEncodedStoreInt(b, vm, nextKeyMethod, saccBoxVar, pVar, mVar, stateVar, a3, tmpL0, tmpL1);
        b._goto(loop);
    }

    private static void emitIntBinOp(
            InsnBuilder b,
            LabelNode lbl,
            LabelNode loop,
            int jvmOp,
            JClass vm,
            JMethod fetchMethod,
            JMethod nextKeyMethod,
            int saccBoxVar,
            int codeVar,
            int stateVar,
            int tokVar,
            int pVar,
            int mVar,
            int a0,
            int a1,
            int a2,
            int tmpL0,
            int tmpL1
    ) {
        b.label(lbl);
        emitFetch(b, vm, fetchMethod, codeVar, stateVar, tokVar, a0);
        emitFetch(b, vm, fetchMethod, codeVar, stateVar, tokVar, a1);
        emitFetch(b, vm, fetchMethod, codeVar, stateVar, tokVar, a2);
        emitEncodedReadInt(b, pVar, mVar, a1);
        emitEncodedReadInt(b, pVar, mVar, a2);
        b.add(new InsnNode(jvmOp));
        emitEncodedStoreInt(b, vm, nextKeyMethod, saccBoxVar, pVar, mVar, stateVar, a0, tmpL0, tmpL1);
        b._goto(loop);
    }

    private static void emitLongBinOp(
            InsnBuilder b,
            LabelNode lbl,
            LabelNode loop,
            int jvmOp,
            boolean shiftRhsInt,
            JClass vm,
            JMethod fetchMethod,
            JMethod nextKeyMethod,
            int saccBoxVar,
            int codeVar,
            int stateVar,
            int tokVar,
            int pVar,
            int mVar,
            int a0,
            int a1,
            int a2,
            int tmpL0,
            int tmpL1
    ) {
        b.label(lbl);
        emitFetch(b, vm, fetchMethod, codeVar, stateVar, tokVar, a0);
        emitFetch(b, vm, fetchMethod, codeVar, stateVar, tokVar, a1);
        emitFetch(b, vm, fetchMethod, codeVar, stateVar, tokVar, a2);
        emitEncodedReadLong(b, pVar, mVar, a1);
        emitEncodedReadLong(b, pVar, mVar, a2);
        if (shiftRhsInt) {
            b.l2i();
        }
        b.add(new InsnNode(jvmOp));
        emitEncodedStoreLong(b, vm, nextKeyMethod, saccBoxVar, pVar, mVar, stateVar, a0, tmpL0, tmpL1);
        b._goto(loop);
    }
}
