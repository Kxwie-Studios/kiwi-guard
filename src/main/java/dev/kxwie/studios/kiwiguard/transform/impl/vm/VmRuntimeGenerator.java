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

import java.nio.charset.StandardCharsets;
import java.util.*;

public final class VmRuntimeGenerator implements Opcodes {
    public static final String EXEC_DESC = "(Ljava/lang/invoke/MethodHandles$Lookup;II[J[Ljava/lang/Object;)Ljava/lang/Object;";

    private VmRuntimeGenerator() {}

    public record GeneratedVm(JClass vmClass, JMethod execMethod, StackFrameProbeClassGenerator probeGen) {}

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
        var swField = vm.createField(ACC_PRIVATE | ACC_STATIC | ACC_FINAL,
                context.dictionary().newFieldName(vm, "[[I"), "[[I");

        long descKey = rng.nextLong();
        var decStrMethod = generateDecryptStr(context, vm, descKey, isa.arxMix);
        var unpackIntsMethod = generateUnpackInts(context, vm, isa.packMul);
        var loadClsMethod = generateLoadClass(context, vm, clsPoolField, decStrMethod, isa.clsSalt);
        var invokeMemMethod = generateInvokeMember(context, vm, memPoolField, mhCacheField, decStrMethod, isa);
        var newPrimArrMethod = generateNewPrimArr(context, vm);
        var newObjArrMethod = generateNewObjArr(context, vm, loadClsMethod);
        var primLoadMethod = generatePrimArrLoad(context, vm);
        var primStoreMethod = generatePrimArrStore(context, vm);
        var convMethod = generateConv(context, vm);
        var cmp1Method = generateCmp1(context, vm);
        var cmp2Method = generateCmp2(context, vm);
        var rethrowMethod = generateRethrow(context, vm);

        generateClinit(context, vm, isa, pool, methods, descKey, rng,
                codeField, initRkField, strPoolField, clsPoolField, memPoolField, mhCacheField, swField, unpackIntsMethod);

        var execMethod = generateExec(context, vm, isa, probeClass, probeGen.instanceField,
                codeField, initRkField, strPoolField, swField,
                decStrMethod, loadClsMethod, invokeMemMethod,
                newPrimArrMethod, newObjArrMethod, primLoadMethod, primStoreMethod,
                convMethod, cmp1Method, cmp2Method, rethrowMethod);

        context.addArtificial(vm);
        return new GeneratedVm(vm, execMethod, probeGen);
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
            JField swField,
            JMethod unpackIntsMethod
    ) {
        var clinit = vm.findOrCreateClinit();
        var b = new InsnBuilder().label(new LabelNode());

        b._int(methods.size()).anewarray("[I").field(PUTSTATIC, vm.name(), codeField.name(), codeField.desc());
        b._int(methods.size()).newarray(T_INT).field(PUTSTATIC, vm.name(), initRkField.name(), initRkField.desc());
        for (int i = 0; i < methods.size(); i++) {
            var cm = methods.get(i);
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

        clinit.insns().insert(b.result());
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
            int pVar,
            int mVar,
            int dstVar,
            int retTmpVar,
            int maskTmpVar,
            VmIsa isa
    ) {
        b._var(LSTORE, retTmpVar)
                ._var(ALOAD, mVar)._var(ILOAD, dstVar).laload()
                ._long(isa.regMaskMul).lmul()
                ._long(isa.regMaskAdd).ladd()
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
            JMethod decStr,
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
                .field(GETSTATIC, vm.name(), mhCacheField.name(), mhCacheField.desc())
                ._var(ILOAD, idxVar)
                ._var(ALOAD, mhVar)
                .aastore()

                .label(haveMh)
                ._var(ALOAD, mhVar)
                .method(INVOKEVIRTUAL, "java/lang/invoke/MethodHandle", "type", "()Ljava/lang/invoke/MethodType;")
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
                .method(INVOKEVIRTUAL, "java/lang/invoke/MethodHandle", "invokeWithArguments", "([Ljava/lang/Object;)Ljava/lang/Object;")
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
        emitMaskedStoreInvoke(b, pVar, mVar, dstVar, retTmpVar, maskTmpVar, isa);

        b.label(retChar)
                ._var(ALOAD, resVar)
                .type(CHECKCAST, "java/lang/Character")
                .method(INVOKEVIRTUAL, "java/lang/Character", "charValue", "()C")
                .i2l();
        emitMaskedStoreInvoke(b, pVar, mVar, dstVar, retTmpVar, maskTmpVar, isa);

        b.label(retPrim)
                ._var(ALOAD, resVar)
                .type(CHECKCAST, "java/lang/Number")
                .method(INVOKEVIRTUAL, "java/lang/Number", "longValue", "()J");
        emitMaskedStoreInvoke(b, pVar, mVar, dstVar, retTmpVar, maskTmpVar, isa);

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
            JField codeField,
            JField initRkField,
            JField strPoolField,
            JField swField,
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
            JMethod rethrowMethod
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
        int tmpL0 = exec.allocVar(Type.LONG_TYPE);
        int tmpL1 = exec.allocVar(Type.LONG_TYPE);
        int tmpL2 = exec.allocVar(Type.LONG_TYPE);
        int tmpL3 = exec.allocVar(Type.LONG_TYPE);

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

        var b = new InsnBuilder(exec.insns())
                .label(new LabelNode())
                .field(GETSTATIC, "java/lang/StackWalker$Option", "RETAIN_CLASS_REFERENCE", "Ljava/lang/StackWalker$Option;")
                .method(INVOKESTATIC, "java/lang/StackWalker", "getInstance", "(Ljava/lang/StackWalker$Option;)Ljava/lang/StackWalker;")
                .field(GETSTATIC, probeClass.name(), probeInstanceField.name(), probeInstanceField.desc())
                .method(INVOKEVIRTUAL, "java/lang/StackWalker", "walk", "(Ljava/util/function/Function;)Ljava/lang/Object;")
                .type(CHECKCAST, "java/lang/Long")
                .method(INVOKEVIRTUAL, "java/lang/Long", "longValue", "()J")
                ._var(LSTORE, tmpL0)
                ._var(ILOAD, tokVar)
                ._var(LLOAD, tmpL0).l2i().ixor()
                ._var(LLOAD, tmpL0)._int(32).lushr().l2i().ixor()
                ._var(ISTORE, tokVar)
                .field(GETSTATIC, vm.name(), codeField.name(), codeField.desc())
                ._var(ILOAD, midVar).aaload()._var(ASTORE, codeVar)
                ._int(2).newarray(T_INT)._var(ASTORE, stateVar)
                ._var(ALOAD, stateVar)._int(0)._int(0).iastore()
                ._var(ALOAD, stateVar)._int(1)
                .field(GETSTATIC, vm.name(), initRkField.name(), initRkField.desc())
                ._var(ILOAD, midVar).iaload().iastore()
                ._var(ALOAD, pVar).arraylength().newarray(T_LONG)._var(ASTORE, mVar)
                ._var(ILOAD, tokVar).i2l()._int(32).lshl()
                ._var(ALOAD, stateVar)._int(1).iaload().i2l()._long(0xFFFFFFFFL).land().lxor()
                ._var(ILOAD, midVar).i2l()._long(isa.regMaskMul).lmul().lxor()
                ._var(LSTORE, tmpL0)
                ._int(0)._var(ISTORE, a0)
                .label(initMaskLoop)
                ._var(ILOAD, a0)._var(ALOAD, mVar).arraylength().jump(IF_ICMPGE, initMaskDone)
                ._var(LLOAD, tmpL0)._long(isa.regMaskMul).lmul()._long(isa.regMaskAdd).ladd()._var(LSTORE, tmpL0)
                ._var(ALOAD, mVar)._var(ILOAD, a0)._var(LLOAD, tmpL0).lastore()
                ._var(ALOAD, pVar)._var(ILOAD, a0)
                ._var(ALOAD, pVar)._var(ILOAD, a0).laload()
                ._var(LLOAD, tmpL0).lxor().lastore()
                .iinc(a0, 1)
                ._goto(initMaskLoop)
                .label(initMaskDone)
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
        emitEncodedStoreLong(b, pVar, mVar, stateVar, isa, a0, tmpL0, tmpL1);
        b._goto(loop);

        b.label(lRmov);
        emitFetch(b, vm, fetchMethod, codeVar, stateVar, tokVar, a0);
        emitFetch(b, vm, fetchMethod, codeVar, stateVar, tokVar, a1);
        b._var(ALOAD, rVar)._var(ILOAD, a0)._var(ALOAD, rVar)._var(ILOAD, a1).aaload().aastore()._goto(loop);

        b.label(lLdi);
        emitFetch(b, vm, fetchMethod, codeVar, stateVar, tokVar, a0);
        emitFetch(b, vm, fetchMethod, codeVar, stateVar, tokVar, a1);
        b._var(ILOAD, a1).i2l();
        emitEncodedStoreLong(b, pVar, mVar, stateVar, isa, a0, tmpL0, tmpL1);
        b._goto(loop);

        b.label(lLdl);
        emitFetch(b, vm, fetchMethod, codeVar, stateVar, tokVar, a0);
        emitFetch(b, vm, fetchMethod, codeVar, stateVar, tokVar, a1);
        emitFetch(b, vm, fetchMethod, codeVar, stateVar, tokVar, a2);
        b._var(ILOAD, a2).i2l()._int(32).lshl()
                ._var(ILOAD, a1).i2l()._long(0xFFFFFFFFL).land()
                .lor();
        emitEncodedStoreLong(b, pVar, mVar, stateVar, isa, a0, tmpL0, tmpL1);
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
        emitEncodedReadInt(b, pVar, mVar, a0);
        b._var(ILOAD, a1).iadd();
        emitEncodedStoreInt(b, pVar, mVar, stateVar, isa, a0, tmpL0, tmpL1);
        b._goto(loop);

        emitIntMbaAliases(b, lIadd, loop, IADD, vm, fetchMethod, isa, codeVar, stateVar, tokVar, pVar, mVar, a0, a1, a2, tmpI0, tmpI1, tmpL0, tmpL1);
        emitIntMbaAliases(b, lIsub, loop, ISUB, vm, fetchMethod, isa, codeVar, stateVar, tokVar, pVar, mVar, a0, a1, a2, tmpI0, tmpI1, tmpL0, tmpL1);
        emitIntMbaAliases(b, lImul, loop, IMUL, vm, fetchMethod, isa, codeVar, stateVar, tokVar, pVar, mVar, a0, a1, a2, tmpI0, tmpI1, tmpL0, tmpL1);
        emitIntBinOp(b, lIdiv, loop, IDIV, vm, fetchMethod, isa, codeVar, stateVar, tokVar, pVar, mVar, a0, a1, a2, tmpL0, tmpL1);
        emitIntBinOp(b, lIrem, loop, IREM, vm, fetchMethod, isa, codeVar, stateVar, tokVar, pVar, mVar, a0, a1, a2, tmpL0, tmpL1);
        emitIntMbaAliases(b, lIxor, loop, IXOR, vm, fetchMethod, isa, codeVar, stateVar, tokVar, pVar, mVar, a0, a1, a2, tmpI0, tmpI1, tmpL0, tmpL1);
        emitIntMbaAliases(b, lIand, loop, IAND, vm, fetchMethod, isa, codeVar, stateVar, tokVar, pVar, mVar, a0, a1, a2, tmpI0, tmpI1, tmpL0, tmpL1);
        emitIntMbaAliases(b, lIor, loop, IOR, vm, fetchMethod, isa, codeVar, stateVar, tokVar, pVar, mVar, a0, a1, a2, tmpI0, tmpI1, tmpL0, tmpL1);
        emitIntBinOp(b, lIshl, loop, ISHL, vm, fetchMethod, isa, codeVar, stateVar, tokVar, pVar, mVar, a0, a1, a2, tmpL0, tmpL1);
        emitIntBinOp(b, lIshr, loop, ISHR, vm, fetchMethod, isa, codeVar, stateVar, tokVar, pVar, mVar, a0, a1, a2, tmpL0, tmpL1);
        emitIntBinOp(b, lIushr, loop, IUSHR, vm, fetchMethod, isa, codeVar, stateVar, tokVar, pVar, mVar, a0, a1, a2, tmpL0, tmpL1);

        b.label(lIneg);
        emitFetch(b, vm, fetchMethod, codeVar, stateVar, tokVar, a0);
        emitFetch(b, vm, fetchMethod, codeVar, stateVar, tokVar, a1);
        emitEncodedReadInt(b, pVar, mVar, a1);
        b.ineg();
        emitEncodedStoreInt(b, pVar, mVar, stateVar, isa, a0, tmpL0, tmpL1);
        b._goto(loop);

        emitLongMbaAliases(b, lLadd, loop, LADD, vm, fetchMethod, isa, codeVar, stateVar, tokVar, pVar, mVar, a0, a1, a2, tmpL0, tmpL1, tmpL2, tmpL3);
        emitLongMbaAliases(b, lLsub, loop, LSUB, vm, fetchMethod, isa, codeVar, stateVar, tokVar, pVar, mVar, a0, a1, a2, tmpL0, tmpL1, tmpL2, tmpL3);
        emitLongBinOp(b, lLmul, loop, LMUL, false, vm, fetchMethod, isa, codeVar, stateVar, tokVar, pVar, mVar, a0, a1, a2, tmpL0, tmpL1);
        emitLongBinOp(b, lLdiv, loop, LDIV, false, vm, fetchMethod, isa, codeVar, stateVar, tokVar, pVar, mVar, a0, a1, a2, tmpL0, tmpL1);
        emitLongBinOp(b, lLrem, loop, LREM, false, vm, fetchMethod, isa, codeVar, stateVar, tokVar, pVar, mVar, a0, a1, a2, tmpL0, tmpL1);
        emitLongMbaAliases(b, lLxor, loop, LXOR, vm, fetchMethod, isa, codeVar, stateVar, tokVar, pVar, mVar, a0, a1, a2, tmpL0, tmpL1, tmpL2, tmpL3);
        emitLongBinOp(b, lLand, loop, LAND, false, vm, fetchMethod, isa, codeVar, stateVar, tokVar, pVar, mVar, a0, a1, a2, tmpL0, tmpL1);
        emitLongBinOp(b, lLor, loop, LOR, false, vm, fetchMethod, isa, codeVar, stateVar, tokVar, pVar, mVar, a0, a1, a2, tmpL0, tmpL1);
        emitLongBinOp(b, lLshl, loop, LSHL, true, vm, fetchMethod, isa, codeVar, stateVar, tokVar, pVar, mVar, a0, a1, a2, tmpL0, tmpL1);
        emitLongBinOp(b, lLshr, loop, LSHR, true, vm, fetchMethod, isa, codeVar, stateVar, tokVar, pVar, mVar, a0, a1, a2, tmpL0, tmpL1);
        emitLongBinOp(b, lLushr, loop, LUSHR, true, vm, fetchMethod, isa, codeVar, stateVar, tokVar, pVar, mVar, a0, a1, a2, tmpL0, tmpL1);

        b.label(lLneg);
        emitFetch(b, vm, fetchMethod, codeVar, stateVar, tokVar, a0);
        emitFetch(b, vm, fetchMethod, codeVar, stateVar, tokVar, a1);
        emitEncodedReadLong(b, pVar, mVar, a1);
        b.lneg();
        emitEncodedStoreLong(b, pVar, mVar, stateVar, isa, a0, tmpL0, tmpL1);
        b._goto(loop);

        b.label(lLcmp);
        emitFetch(b, vm, fetchMethod, codeVar, stateVar, tokVar, a0);
        emitFetch(b, vm, fetchMethod, codeVar, stateVar, tokVar, a1);
        emitFetch(b, vm, fetchMethod, codeVar, stateVar, tokVar, a2);
        emitEncodedReadLong(b, pVar, mVar, a1);
        emitEncodedReadLong(b, pVar, mVar, a2);
        b.lcmp();
        emitEncodedStoreInt(b, pVar, mVar, stateVar, isa, a0, tmpL0, tmpL1);
        b._goto(loop);

        emitFusedIntOp(b, lFusedIaddIxor, loop, IADD, 1, IXOR, 2, vm, fetchMethod, isa, codeVar, stateVar, tokVar, pVar, mVar, a0, a1, a2, a3, a4, a5, tmpI0, tmpI1, tmpL0, tmpL1);
        emitFusedIntOp(b, lFusedImulIadd, loop, IMUL, 1, IADD, 2, vm, fetchMethod, isa, codeVar, stateVar, tokVar, pVar, mVar, a0, a1, a2, a3, a4, a5, tmpI0, tmpI1, tmpL0, tmpL1);
        emitFusedIntOp(b, lFusedIxorIadd, loop, IXOR, 1, IADD, 0, vm, fetchMethod, isa, codeVar, stateVar, tokVar, pVar, mVar, a0, a1, a2, a3, a4, a5, tmpI0, tmpI1, tmpL0, tmpL1);

        b.label(lConv);
        emitFetch(b, vm, fetchMethod, codeVar, stateVar, tokVar, a0);
        emitFetch(b, vm, fetchMethod, codeVar, stateVar, tokVar, a1);
        emitFetch(b, vm, fetchMethod, codeVar, stateVar, tokVar, a2);
        b._var(ILOAD, a0);
        emitEncodedReadLong(b, pVar, mVar, a2);
        b.method(INVOKESTATIC, vm.name(), convMethod.name(), convMethod.desc());
        emitEncodedStoreLong(b, pVar, mVar, stateVar, isa, a1, tmpL0, tmpL1);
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
        emitEncodedStoreInt(b, pVar, mVar, stateVar, isa, a0, tmpL0, tmpL1);
        b._goto(loop);

        b.label(lPALoad);
        emitFetch(b, vm, fetchMethod, codeVar, stateVar, tokVar, a0);
        emitFetch(b, vm, fetchMethod, codeVar, stateVar, tokVar, a1);
        emitFetch(b, vm, fetchMethod, codeVar, stateVar, tokVar, a2);
        emitFetch(b, vm, fetchMethod, codeVar, stateVar, tokVar, a3);
        b._var(ILOAD, a0)._var(ALOAD, rVar)._var(ILOAD, a2).aaload();
        emitEncodedReadInt(b, pVar, mVar, a3);
        b.method(INVOKESTATIC, vm.name(), primLoad.name(), primLoad.desc());
        emitEncodedStoreLong(b, pVar, mVar, stateVar, isa, a1, tmpL0, tmpL1);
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
        emitEncodedStoreInt(b, pVar, mVar, stateVar, isa, a0, tmpL0, tmpL1);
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
        b._null()._areturn();

        b.label(lRetP);
        emitFetch(b, vm, fetchMethod, codeVar, stateVar, tokVar, a0);
        emitEncodedReadLong(b, pVar, mVar, a0);
        b.method(INVOKESTATIC, "java/lang/Long", "valueOf", "(J)Ljava/lang/Long;")
                ._areturn();

        b.label(lRetR);
        emitFetch(b, vm, fetchMethod, codeVar, stateVar, tokVar, a0);
        b._var(ALOAD, rVar)._var(ILOAD, a0).aaload()._areturn();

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
                .athrow();

        return exec;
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
            int pVar,
            int mVar,
            int stateVar,
            VmIsa isa,
            int dstVar,
            int tmpL0,
            int tmpL1
    ) {
        b._var(LSTORE, tmpL0)
                ._var(ALOAD, mVar)._var(ILOAD, dstVar).laload()
                ._long(isa.regMaskMul).lmul()
                ._long(isa.regMaskAdd).ladd()
                ._var(ALOAD, stateVar)._int(1).iaload().i2l()._long(isa.arxMix.saltA()).lmul().lxor()
                ._var(LSTORE, tmpL1)
                ._var(ALOAD, mVar)._var(ILOAD, dstVar)._var(LLOAD, tmpL1).lastore()
                ._var(ALOAD, pVar)._var(ILOAD, dstVar)._var(LLOAD, tmpL0)._var(LLOAD, tmpL1).lxor().lastore();
    }

    private static void emitEncodedStoreInt(
            InsnBuilder b,
            int pVar,
            int mVar,
            int stateVar,
            VmIsa isa,
            int dstVar,
            int tmpL0,
            int tmpL1
    ) {
        b.i2l();
        emitEncodedStoreLong(b, pVar, mVar, stateVar, isa, dstVar, tmpL0, tmpL1);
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
            emitEncodedStoreInt(b, pVar, mVar, stateVar, isa, a0, tmpL0, tmpL1);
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
        emitEncodedStoreInt(b, pVar, mVar, stateVar, isa, a0, tmpL0, tmpL1);

        emitEncodedReadInt(b, pVar, mVar, a4);
        b._var(ISTORE, tmpI0);
        emitEncodedReadInt(b, pVar, mVar, a5);
        b._var(ISTORE, tmpI1);
        emitIntMbaCore(b, opB, varB, isa, tmpI0, tmpI1);
        emitEncodedStoreInt(b, pVar, mVar, stateVar, isa, a3, tmpL0, tmpL1);
        b._goto(loop);
    }

    private static void emitIntBinOp(
            InsnBuilder b,
            LabelNode lbl,
            LabelNode loop,
            int jvmOp,
            JClass vm,
            JMethod fetchMethod,
            VmIsa isa,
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
        emitEncodedStoreInt(b, pVar, mVar, stateVar, isa, a0, tmpL0, tmpL1);
        b._goto(loop);
    }

    private static void emitLongMbaCore(InsnBuilder b, int jvmOp, int variant, int xVar, int yVar) {
        switch (jvmOp) {
            case LADD -> {
                switch (variant % 3) {
                    case 0 -> b._var(LLOAD, xVar)._var(LLOAD, yVar).lxor()
                            ._var(LLOAD, xVar)._var(LLOAD, yVar).land()._int(1).lshl().ladd();
                    case 1 -> b._var(LLOAD, xVar)._var(LLOAD, yVar).lor()
                            ._var(LLOAD, xVar)._var(LLOAD, yVar).land().ladd();
                    default -> b._var(LLOAD, xVar)._var(LLOAD, yVar).lor()._int(1).lshl()
                            ._var(LLOAD, xVar)._var(LLOAD, yVar).lxor().lsub();
                }
            }
            case LSUB -> {
                switch (variant % 3) {
                    case 0 -> b._var(LLOAD, xVar)._var(LLOAD, yVar).lxor()
                            ._var(LLOAD, xVar)._long(-1L).lxor()._var(LLOAD, yVar).land()._int(1).lshl().lsub();
                    case 1 -> b._var(LLOAD, xVar)._var(LLOAD, yVar)._long(-1L).lxor().land()._int(1).lshl()
                            ._var(LLOAD, xVar)._var(LLOAD, yVar).lxor().lsub();
                    default -> b._var(LLOAD, xVar)._var(LLOAD, yVar)._long(-1L).lxor().ladd()._long(1L).ladd();
                }
            }
            case LXOR -> {
                switch (variant % 3) {
                    case 0 -> b._var(LLOAD, xVar)._var(LLOAD, yVar).lor()
                            ._var(LLOAD, xVar)._var(LLOAD, yVar).land().lsub();
                    case 1 -> b._var(LLOAD, xVar)._var(LLOAD, yVar).ladd()
                            ._var(LLOAD, xVar)._var(LLOAD, yVar).land()._int(1).lshl().lsub();
                    default -> b._var(LLOAD, xVar)._var(LLOAD, yVar).lor()
                            ._var(LLOAD, xVar)._var(LLOAD, yVar).land()._long(-1L).lxor().land();
                }
            }
            default -> b._var(LLOAD, xVar)._var(LLOAD, yVar).add(new InsnNode(jvmOp));
        }
    }

    private static void emitLongMbaAliases(
            InsnBuilder b,
            LabelNode[] lbls,
            LabelNode loop,
            int jvmOp,
            JClass vm,
            JMethod fetchMethod,
            VmIsa isa,
            int codeVar,
            int stateVar,
            int tokVar,
            int pVar,
            int mVar,
            int a0,
            int a1,
            int a2,
            int tmpL0,
            int tmpL1,
            int tmpL2,
            int tmpL3
    ) {
        for (int i = 0; i < lbls.length; i++) {
            b.label(lbls[i]);
            emitFetch(b, vm, fetchMethod, codeVar, stateVar, tokVar, a0);
            emitFetch(b, vm, fetchMethod, codeVar, stateVar, tokVar, a1);
            emitFetch(b, vm, fetchMethod, codeVar, stateVar, tokVar, a2);
            emitEncodedReadLong(b, pVar, mVar, a1);
            b._var(LSTORE, tmpL2);
            emitEncodedReadLong(b, pVar, mVar, a2);
            b._var(LSTORE, tmpL3);
            emitLongMbaCore(b, jvmOp, i, tmpL2, tmpL3);
            emitEncodedStoreLong(b, pVar, mVar, stateVar, isa, a0, tmpL0, tmpL1);
            b._goto(loop);
        }
    }

    private static void emitLongBinOp(
            InsnBuilder b,
            LabelNode lbl,
            LabelNode loop,
            int jvmOp,
            boolean shiftRhsInt,
            JClass vm,
            JMethod fetchMethod,
            VmIsa isa,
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
        emitEncodedStoreLong(b, pVar, mVar, stateVar, isa, a0, tmpL0, tmpL1);
        b._goto(loop);
    }
}
