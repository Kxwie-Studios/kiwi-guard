package dev.kxwie.studios.kiwiguard.transform.impl.data;

import dev.kxwie.studios.kiwiguard.analysis.interpreter.SimpleFrame;
import dev.kxwie.studios.kiwiguard.classgen.impl.StackFrameProbeClassGenerator;
import dev.kxwie.studios.kiwiguard.context.Context;
import dev.kxwie.studios.kiwiguard.exclude.Exclusions;
import dev.kxwie.studios.kiwiguard.property.Property;
import dev.kxwie.studios.kiwiguard.transform.Transformer;
import dev.kxwie.studios.kiwiguard.transform.impl.vm.BytecodeVirtualizerTransformer;
import dev.kxwie.studios.kiwiguard.tree.impl.JClass;
import dev.kxwie.studios.kiwiguard.tree.impl.JField;
import dev.kxwie.studios.kiwiguard.tree.impl.JMethod;
import dev.kxwie.studios.kiwiguard.utils.ASMUtils;
import dev.kxwie.studios.kiwiguard.utils.InsnBuilder;
import dev.kxwie.studios.kiwiguard.utils.MathPermutations;
import org.objectweb.asm.ConstantDynamic;
import org.objectweb.asm.Handle;
import org.objectweb.asm.Type;
import org.objectweb.asm.tree.*;
import org.objectweb.asm.tree.analysis.Analyzer;
import org.objectweb.asm.tree.analysis.Frame;
import org.objectweb.asm.tree.analysis.SourceInterpreter;
import org.objectweb.asm.tree.analysis.SourceValue;

import java.nio.charset.StandardCharsets;
import java.util.*;

public class StaticArrayShieldTransformer extends Transformer {
    private static final int MIN_ARRAY_LEN = 2;
    private static final int MAX_ARRAY_LEN = 4096;

    private record InitMatch(
            JClass owner,
            JField field,
            boolean isByte,
            int[] values,
            List<AbstractInsnNode> initInsns,
            FieldInsnNode putStatic
    ) {}

    private record AccessSite(
            JMethod method,
            AbstractInsnNode producerInsn,
            AbstractInsnNode consumerInsn,
            boolean isLength
    ) {}

    private record CachedLocalSite(
            JMethod method,
            FieldInsnNode getStatic,
            VarInsnNode astore
    ) {}

    private record ShieldPlan(
            InitMatch init,
            List<AccessSite> sites,
            List<CachedLocalSite> cachedLocals
    ) {}

    public StaticArrayShieldTransformer() {
        super("Static Array Shield", "staticArrayShield");
    }

    @Override
    public void transform(Context context) {
        var rng = rng(context);
        var candidates = new ArrayList<InitMatch>();

        for (var clazz : context.classes()) {
            if (clazz.isModule() || clazz.isInterface() || clazz.isAnnotation() || clazz.isEnum() || clazz.isRecord())
                continue;
            if (Exclusions.STATIC_ARRAY_SHIELD.excluded(clazz))
                continue;

            var clinitOpt = clazz.findMethod("<clinit>", "()V");
            if (clinitOpt.isEmpty())
                continue;

            var clinit = clinitOpt.get();
            findConstantArrayInits(clazz, clinit, candidates);
        }

        if (candidates.isEmpty())
            return;

        var handleReferencedFields = collectHandleReferencedFields(context);
        var plans = new ArrayList<ShieldPlan>();

        for (var candidate : candidates) {
            var key = candidate.owner().name() + "." + candidate.field().name() + candidate.field().desc();
            if (handleReferencedFields.contains(key))
                continue;

            var plan = verifyReadOnlyNonEscaping(context, candidate);
            if (plan != null) {
                plans.add(plan);
            }
        }

        if (plans.isEmpty())
            return;

        var oracle = context.createClass("java/lang/Object", ACC_PUBLIC | ACC_FINAL);
        oracle.properties().add(Property.SYNTHETIC_HELPER);
        oracle.properties().add(Property.ARRAY_ORACLE);
        oracle.properties().add(Property.IGNORE_ARRAY_SHIELD);

        var mixer = MathPermutations.ArxMix64.random(rng);
        int packMul = rng.nextInt() | 1;
        if (packMul == 1 || packMul == -1) packMul = 0x3D1B7A29;

        var virtualizer = context.findTransformer(BytecodeVirtualizerTransformer.class);
        StackFrameProbeClassGenerator probeGen = null;
        JClass probeClass = null;
        for (var plan : plans) {
            boolean anyVirt = virtualizer != null && plan.sites().stream()
                    .anyMatch(s -> virtualizer.willTarget(s.method().owner(), s.method()));
            if (!anyVirt) {
                probeGen = new StackFrameProbeClassGenerator(rng);
                probeClass = probeGen.create(context);
                break;
            }
        }

        var mixMethod = generateArxMix32(context, oracle, mixer);
        mixMethod.properties().add(Property.IGNORE_FLOW);
        mixMethod.properties().add(Property.IGNORE_MBA);
        var unpackMethod = generateUnpackInts(context, oracle, packMul);
        unpackMethod.properties().add(Property.IGNORE_FLOW);
        unpackMethod.properties().add(Property.IGNORE_MBA);
        var oracleClinit = oracle.findOrCreateClinit();
        oracleClinit.properties().add(Property.IGNORE_FLOW);
        oracleClinit.properties().add(Property.IGNORE_MBA);
        var oracleClinitBuilder = new InsnBuilder();

        JField runtimeNonceField = null;
        JMethod mintCallerMethod = null;
        Map<JClass, JField> ownerTokenFields = new IdentityHashMap<>();
        if (probeGen != null && probeClass != null) {
            runtimeNonceField = oracle.createField(ACC_PRIVATE | ACC_STATIC | ACC_FINAL,
                    context.dictionary().newFieldName(oracle, "I"), "I");
            oracleClinitBuilder
                    .method(INVOKESTATIC, "java/lang/System", "nanoTime", "()J")
                    .dup2()
                    ._int(32).lushr().lxor().l2i()
                    .add(new LdcInsnNode(Type.getObjectType(oracle.name())))
                    .method(INVOKESTATIC, "java/lang/System", "identityHashCode", "(Ljava/lang/Object;)I")
                    .ixor()
                    ._int(1).ior()
                    .field(PUTSTATIC, oracle.name(), runtimeNonceField.name(), "I");

            var mintName = context.dictionary().newMethodName(oracle, "()I");
            mintCallerMethod = oracle.createMethod(ACC_PUBLIC | ACC_STATIC, mintName, "()I");
            mintCallerMethod.properties().add(Property.IGNORE_FLOW);
            mintCallerMethod.properties().add(Property.IGNORE_MBA);
            int chSlot = mintCallerMethod.allocVar(Type.LONG_TYPE);
            new InsnBuilder(mintCallerMethod.insns())
                    .label(new LabelNode())
                    .field(GETSTATIC, probeClass.name(), probeGen.walkerField.name(), probeGen.walkerField.desc())
                    .field(GETSTATIC, probeClass.name(), probeGen.instanceField.name(), probeGen.instanceField.desc())
                    .method(INVOKEVIRTUAL, "java/lang/StackWalker", "walk", "(Ljava/util/function/Function;)Ljava/lang/Object;")
                    .type(CHECKCAST, "java/lang/Long")
                    .method(INVOKEVIRTUAL, "java/lang/Long", "longValue", "()J")
                    ._var(LSTORE, chSlot)
                    ._var(LLOAD, chSlot).l2i()
                    ._var(LLOAD, chSlot)._int(32).lushr().l2i().ixor()
                    .field(GETSTATIC, oracle.name(), runtimeNonceField.name(), "I")
                    .ixor()
                    ._ireturn();
        }

        for (var plan : plans) {
            boolean anyVirt = virtualizer != null && plan.sites().stream()
                    .anyMatch(s -> virtualizer.willTarget(s.method().owner(), s.method()));
            boolean useCallerMint = !anyVirt && probeGen != null && probeClass != null
                    && plan.sites().stream().allMatch(s -> !s.method().owner().isInterface());
            applyShieldPlan(context, rng, oracle, mixer, packMul,
                    anyVirt ? null : probeGen, anyVirt ? null : probeClass,
                    useCallerMint ? runtimeNonceField : null,
                    useCallerMint ? mintCallerMethod : null,
                    ownerTokenFields,
                    mixMethod, unpackMethod, oracleClinitBuilder, plan);
            markChange();
        }

        oracleClinit.insns().insert(oracleClinitBuilder.result());
        context.addArtificial(oracle);
    }

    private void applyShieldPlan(
            Context context,
            Random rng,
            JClass oracle,
            MathPermutations.ArxMix64 mixer,
            int packMul,
            StackFrameProbeClassGenerator probeGen,
            JClass probeClass,
            JField runtimeNonceField,
            JMethod mintCallerMethod,
            Map<JClass, JField> ownerTokenFields,
            JMethod mixMethod,
            JMethod unpackMethod,
            InsnBuilder oracleClinitBuilder,
            ShieldPlan plan
    ) {
        var init = plan.init();
        int n = init.values().length;
        int m = Integer.highestOneBit(Math.max(1, n - 1)) << 1;
        int oddMulA = rng.nextInt() | 1;
        if (oddMulA == 1 || oddMulA == -1) oddMulA = 0x3D1B7A29;
        int permXorA = rng.nextInt();
        int oddMulB = rng.nextInt() | 1;
        if (oddMulB == 1 || oddMulB == -1) oddMulB = 0x71E39C45;
        int permXorB = rng.nextInt();
        long buildKey = rng.nextLong();
        int callerToken = rng.nextInt();

        int[] shareA = new int[m];
        int[] shareB = new int[m];
        for (int i = 0; i < m; i++) {
            shareA[i] = rng.nextInt();
            shareB[i] = rng.nextInt();
        }
        for (int i = 0; i < n; i++) {
            int slotA = ((i * oddMulA) ^ permXorA) & (m - 1);
            int slotB = ((i * oddMulB) ^ permXorB) & (m - 1);
            long z = ((long) i * mixer.saltA()) ^ ((long) callerToken * mixer.saltB()) ^ buildKey;
            int mask = mixer.mix32(z);
            int raw = init.isByte() ? (init.values()[i] & 0xFF) : init.values()[i];
            int partB = shareB[slotB];
            shareA[slotA] = (raw ^ mask) ^ partB;
        }

        var fieldAName = context.dictionary().newFieldName(oracle, "[I");
        var fieldA = oracle.createField(ACC_PRIVATE | ACC_STATIC | ACC_FINAL, fieldAName, "[I");
        fieldA.properties().add(Property.IGNORE_ARRAY_SHIELD);
        var fieldBName = context.dictionary().newFieldName(oracle, "[I");
        var fieldB = oracle.createField(ACC_PRIVATE | ACC_STATIC | ACC_FINAL, fieldBName, "[I");
        fieldB.properties().add(Property.IGNORE_ARRAY_SHIELD);

        int packKeyA = rng.nextInt();
        int packKeyB = rng.nextInt();
        var packedStrA = encodeIntArray(shareA, packKeyA, packMul);
        var packedStrB = encodeIntArray(shareB, packKeyB, packMul);

        oracleClinitBuilder
                .add(context.properties().add(new LdcInsnNode(packedStrA), Property.IGNORE_STRING))
                ._int(packKeyA).addProps(context, Property.IGNORE_INTEGER)
                .method(INVOKESTATIC, oracle.name(), unpackMethod.name(), unpackMethod.desc()).addProps(context, Property.IGNORE_REF_OBFUSCATION)
                .field(PUTSTATIC, oracle.name(), fieldAName, "[I")
                .add(context.properties().add(new LdcInsnNode(packedStrB), Property.IGNORE_STRING))
                ._int(packKeyB).addProps(context, Property.IGNORE_INTEGER)
                .method(INVOKESTATIC, oracle.name(), unpackMethod.name(), unpackMethod.desc()).addProps(context, Property.IGNORE_REF_OBFUSCATION)
                .field(PUTSTATIC, oracle.name(), fieldBName, "[I");

        var getterName = context.dictionary().newMethodName(oracle, "(II)I");
        var getter = oracle.createMethod(ACC_PUBLIC | ACC_STATIC, getterName, "(II)I");
        getter.properties().add(Property.IGNORE_FLOW);
        getter.properties().add(Property.IGNORE_MBA);
        int idxVar = getter.allocVar(Type.INT_TYPE);
        int tokVar = getter.allocVar(Type.INT_TYPE);
        int chVar = getter.allocVar(Type.LONG_TYPE);
        var oobLabel = new LabelNode();
        var okLabel = new LabelNode();

        var gb = new InsnBuilder(getter.insns())
                .label(new LabelNode())
                ._var(ILOAD, idxVar)
                .jump(IFLT, oobLabel)
                ._var(ILOAD, idxVar)
                ._int(n)
                .jump(IF_ICMPLT, okLabel)
                .label(oobLabel)
                .type(NEW, "java/lang/ArrayIndexOutOfBoundsException")
                .dup()
                ._var(ILOAD, idxVar)
                .method(INVOKESPECIAL, "java/lang/ArrayIndexOutOfBoundsException", "<init>", "(I)V")
                .athrow()
                .label(okLabel);

        if (runtimeNonceField != null) {
            gb._var(ILOAD, tokVar)
                    .field(GETSTATIC, oracle.name(), runtimeNonceField.name(), "I")
                    .ixor()
                    ._var(ISTORE, tokVar);
        } else if (probeGen != null && probeClass != null) {
            gb.field(GETSTATIC, probeClass.name(), probeGen.walkerField.name(), probeGen.walkerField.desc())
                    .field(GETSTATIC, probeClass.name(), probeGen.instanceField.name(), probeGen.instanceField.desc())
                    .method(INVOKEVIRTUAL, "java/lang/StackWalker", "walk", "(Ljava/util/function/Function;)Ljava/lang/Object;")
                    .type(CHECKCAST, "java/lang/Long")
                    .method(INVOKEVIRTUAL, "java/lang/Long", "longValue", "()J")
                    ._var(LSTORE, chVar)
                    ._var(ILOAD, tokVar)
                    ._var(LLOAD, chVar).l2i().ixor()
                    ._var(LLOAD, chVar)._int(32).lushr().l2i().ixor()
                    ._var(ISTORE, tokVar);
        }

        gb.field(GETSTATIC, oracle.name(), fieldAName, "[I")
                ._var(ILOAD, idxVar)
                ._int(oddMulA)
                .imul()
                ._int(permXorA)
                .ixor()
                ._int(m - 1)
                .iand()
                .iaload()
                .field(GETSTATIC, oracle.name(), fieldBName, "[I")
                ._var(ILOAD, idxVar)
                ._int(oddMulB)
                .imul()
                ._int(permXorB)
                .ixor()
                ._int(m - 1)
                .iand()
                .iaload()
                .ixor()
                ._var(ILOAD, idxVar)
                .i2l()
                ._long(mixer.saltA())
                .lmul()
                ._var(ILOAD, tokVar)
                .i2l()
                ._long(mixer.saltB())
                .lmul()
                .lxor()
                ._long(buildKey)
                .lxor()
                .method(INVOKESTATIC, oracle.name(), mixMethod.name(), mixMethod.desc())
                .ixor();

        if (init.isByte()) {
            gb.i2b();
        }
        gb._ireturn();

        var methodFrames = new HashMap<JMethod, Map<AbstractInsnNode, SimpleFrame>>();
        for (var site : plan.sites()) {
            var method = site.method();
            var frames = methodFrames.computeIfAbsent(method, mm -> mm.frames(context));
            var frame = frames != null ? frames.get(site.consumerInsn()) : null;

            method.insns().remove(site.producerInsn());

            if (site.isLength()) {
                var lenInsns = emitTokenOrConst(context, method, frame, n);
                method.insns().insertBefore(site.consumerInsn(), lenInsns);
                method.insns().remove(site.consumerInsn());
            } else {
                InsnList callInsns;
                if (runtimeNonceField != null && mintCallerMethod != null && probeGen != null) {
                    var owner = method.owner();
                    var tokField = ownerTokenFields.get(owner);
                    if (tokField == null) {
                        var tokName = context.dictionary().newFieldName(owner, "I");
                        tokField = owner.createField(ACC_PRIVATE | ACC_STATIC | ACC_FINAL, tokName, "I");
                        var ownerClinit = owner.findOrCreateClinit();
                        ownerClinit.insns().insert(new InsnBuilder()
                                .label(new LabelNode())
                                .method(INVOKESTATIC, oracle.name(), mintCallerMethod.name(), mintCallerMethod.desc())
                                .addProps(context, Property.IGNORE_REF_OBFUSCATION)
                                .field(PUTSTATIC, owner.name(), tokField.name(), "I")
                                .result());
                        ownerTokenFields.put(owner, tokField);
                    }
                    long ch = probeGen.computeCallerHashForProbe(
                            owner.name().replace('/', '.'),
                            "<clinit>",
                            "()V"
                    );
                    int siteTok = callerToken ^ ((int) ch) ^ ((int) (ch >>> 32));
                    callInsns = emitTokenOrConst(context, method, frame, siteTok);
                    callInsns.add(new FieldInsnNode(GETSTATIC, owner.name(), tokField.name(), "I"));
                    callInsns.add(new InsnNode(IXOR));
                } else {
                    int siteTok = callerToken;
                    if (probeGen != null) {
                        long ch = probeGen.computeCallerHashForProbe(
                                method.owner().name().replace('/', '.'),
                                method.name(),
                                method.desc()
                        );
                        siteTok = callerToken ^ ((int) ch) ^ ((int) (ch >>> 32));
                    }
                    callInsns = emitTokenOrConst(context, method, frame, siteTok);
                }
                callInsns.add(context.properties().add(
                        new MethodInsnNode(INVOKESTATIC, oracle.name(), getterName, "(II)I", false),
                        Property.IGNORE_REF_OBFUSCATION
                ));
                method.insns().insertBefore(site.consumerInsn(), callInsns);
                method.insns().remove(site.consumerInsn());
            }
        }

        for (var cached : plan.cachedLocals()) {
            cached.method().insns().remove(cached.getStatic());
            cached.method().insns().remove(cached.astore());
        }

        var clinit = init.owner().findMethod("<clinit>", "()V").orElseThrow();
        for (var insn : init.initInsns()) {
            clinit.insns().remove(insn);
        }
        init.owner().remove(init.field());
    }

    private static String encodeIntArray(int[] arr, int packKey, int packMul) {
        var bytes = new byte[arr.length * 4];
        for (int i = 0; i < arr.length; i++) {
            int v = arr[i] ^ (packKey + i * packMul);
            bytes[i * 4] = (byte) (v >>> 24);
            bytes[i * 4 + 1] = (byte) (v >>> 16);
            bytes[i * 4 + 2] = (byte) (v >>> 8);
            bytes[i * 4 + 3] = (byte) v;
        }
        return new String(bytes, StandardCharsets.ISO_8859_1);
    }

    private static InsnList emitTokenOrConst(Context context, JMethod method, SimpleFrame frame, int targetVal) {
        var list = new InsnList();
        if (method.canSalt(frame)) {
            int mask = method.seed();
            int masked = method.salt().value() & mask;
            list.add(method.salt().load());
            list.add(context.properties().add(ASMUtils.pushInt(mask), Property.IGNORE_INTEGER));
            list.add(new InsnNode(IAND));
            list.add(context.properties().add(ASMUtils.pushInt(masked ^ targetVal), Property.IGNORE_INTEGER));
            list.add(new InsnNode(IXOR));
        } else {
            list.add(ASMUtils.pushInt(targetVal));
        }
        return list;
    }

    private static JMethod generateArxMix32(Context context, JClass oracle, MathPermutations.ArxMix64 mixer) {
        var name = context.dictionary().newMethodName(oracle, "(J)I");
        var method = oracle.createMethod(ACC_PRIVATE | ACC_STATIC, name, "(J)I");
        int zVar = method.allocVar(Type.LONG_TYPE);

        var b = new InsnBuilder(method.insns()).label(new LabelNode());
        mixer.emitMix64InPlace(b, zVar);
        b._var(LLOAD, zVar)
                ._var(LLOAD, zVar)
                ._int(32)
                .lushr()
                .lxor()
                .l2i()
                ._ireturn();

        return method;
    }

    private static JMethod generateUnpackInts(Context context, JClass oracle, int packMul) {
        var name = context.dictionary().newMethodName(oracle, "(Ljava/lang/String;I)[I");
        var method = oracle.createMethod(ACC_PRIVATE | ACC_STATIC, name, "(Ljava/lang/String;I)[I");
        int strVar = method.allocVar();
        int keyVar = method.allocVar(Type.INT_TYPE);
        int bytesVar = method.allocVar();
        int lenVar = method.allocVar(Type.INT_TYPE);
        int outVar = method.allocVar();
        int iVar = method.allocVar(Type.INT_TYPE);
        int bVar = method.allocVar(Type.INT_TYPE);

        var loop = new LabelNode();
        var done = new LabelNode();

        new InsnBuilder(method.insns())
                .label(new LabelNode())
                ._var(ALOAD, strVar)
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
                ._var(ILOAD, keyVar)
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

        return method;
    }

    private void findConstantArrayInits(JClass clazz, JMethod clinit, List<InitMatch> out) {
        var referencedLabels = collectReferencedLabels(clinit);
        var arr = clinit.insns().toArray();
        var matchedFields = new HashSet<String>();

        for (int i = 0; i < arr.length; i++) {
            var lenInsn = arr[i];
            if (!ASMUtils.isIntPush(lenInsn))
                continue;

            int len = ASMUtils.getInt(lenInsn);
            if (len < MIN_ARRAY_LEN || len > MAX_ARRAY_LEN)
                continue;

            int nextIdx = nextReal(arr, i + 1, referencedLabels);
            if (nextIdx < 0 || !(arr[nextIdx] instanceof IntInsnNode newArr) || newArr.getOpcode() != NEWARRAY)
                continue;

            boolean isByte;
            int storeOp;
            String expectedDesc;
            if (newArr.operand == T_INT) {
                isByte = false;
                storeOp = IASTORE;
                expectedDesc = "[I";
            } else if (newArr.operand == T_BYTE) {
                isByte = true;
                storeOp = BASTORE;
                expectedDesc = "[B";
            } else {
                continue;
            }

            int[] values = new int[len];
            var matched = new ArrayList<AbstractInsnNode>();
            matched.add(lenInsn);
            matched.add(newArr);

            int cur = nextReal(arr, nextIdx + 1, referencedLabels);
            boolean failed = false;
            FieldInsnNode putStatic = null;

            while (cur >= 0) {
                var insn = arr[cur];
                if (insn.getOpcode() == DUP) {
                    int idxPos = nextReal(arr, cur + 1, referencedLabels);
                    int valPos = idxPos >= 0 ? nextReal(arr, idxPos + 1, referencedLabels) : -1;
                    int stPos = valPos >= 0 ? nextReal(arr, valPos + 1, referencedLabels) : -1;
                    if (stPos < 0 || !ASMUtils.isIntPush(arr[idxPos]) || !ASMUtils.isIntPush(arr[valPos]) || arr[stPos].getOpcode() != storeOp) {
                        failed = true;
                        break;
                    }
                    int elemIdx = ASMUtils.getInt(arr[idxPos]);
                    int elemVal = ASMUtils.getInt(arr[valPos]);
                    if (elemIdx < 0 || elemIdx >= len) {
                        failed = true;
                        break;
                    }
                    values[elemIdx] = isByte ? (byte) elemVal : elemVal;
                    matched.add(insn);
                    matched.add(arr[idxPos]);
                    matched.add(arr[valPos]);
                    matched.add(arr[stPos]);
                    cur = nextReal(arr, stPos + 1, referencedLabels);
                    continue;
                }
                if (insn instanceof FieldInsnNode fi
                        && fi.getOpcode() == PUTSTATIC
                        && fi.owner.equals(clazz.name())
                        && fi.desc.equals(expectedDesc)) {
                    putStatic = fi;
                    matched.add(fi);
                    break;
                }
                failed = true;
                break;
            }

            if (failed || putStatic == null)
                continue;

            var fieldOpt = clazz.findField(putStatic.name, putStatic.desc);
            if (fieldOpt.isEmpty())
                continue;
            var field = fieldOpt.get();
            if (!field.isStatic() || !field.isFinal())
                continue;
            if (field.properties().has(Property.IGNORE_ARRAY_SHIELD))
                continue;
            if (Exclusions.STATIC_ARRAY_SHIELD.excluded(clazz, field))
                continue;
            if (!matchedFields.add(field.name() + field.desc()))
                continue;

            out.add(new InitMatch(clazz, field, isByte, values, matched, putStatic));
            i = cur;
        }
    }

    private static int nextReal(AbstractInsnNode[] arr, int start, Set<LabelNode> referencedLabels) {
        for (int i = start; i < arr.length; i++) {
            var n = arr[i];
            if (n instanceof LineNumberNode || n instanceof FrameNode)
                continue;
            if (n instanceof LabelNode lbl) {
                if (referencedLabels.contains(lbl))
                    return -1;
                continue;
            }
            return i;
        }
        return -1;
    }

    private static Set<LabelNode> collectReferencedLabels(JMethod method) {
        var refs = new HashSet<LabelNode>();
        for (var trap : method.traps()) {
            refs.add(trap.start);
            refs.add(trap.end);
            refs.add(trap.handler);
        }
        for (var insn : method.insns()) {
            if (insn instanceof JumpInsnNode jmp) {
                refs.add(jmp.label);
            } else if (insn instanceof TableSwitchInsnNode ts) {
                refs.add(ts.dflt);
                refs.addAll(ts.labels);
            } else if (insn instanceof LookupSwitchInsnNode ls) {
                refs.add(ls.dflt);
                refs.addAll(ls.labels);
            }
        }
        return refs;
    }

    private static Set<String> collectHandleReferencedFields(Context context) {
        var refs = new HashSet<String>();
        for (var c : context.jarClasses()) {
            for (var m : c.methods()) {
                for (var insn : m.insns()) {
                    if (insn instanceof InvokeDynamicInsnNode indy) {
                        addHandle(refs, indy.bsm);
                        if (indy.bsmArgs != null) {
                            for (var arg : indy.bsmArgs) {
                                if (arg instanceof Handle h) addHandle(refs, h);
                            }
                        }
                    } else if (insn instanceof LdcInsnNode ldc) {
                        if (ldc.cst instanceof Handle h) addHandle(refs, h);
                        if (ldc.cst instanceof ConstantDynamic cd) {
                            addHandle(refs, cd.getBootstrapMethod());
                            for (int i = 0; i < cd.getBootstrapMethodArgumentCount(); i++) {
                                if (cd.getBootstrapMethodArgument(i) instanceof Handle h) addHandle(refs, h);
                            }
                        }
                    }
                }
            }
        }
        return refs;
    }

    private static void addHandle(Set<String> refs, Handle h) {
        if (h == null) return;
        int tag = h.getTag();
        if (tag == H_GETSTATIC || tag == H_PUTSTATIC || tag == H_GETFIELD || tag == H_PUTFIELD) {
            refs.add(h.getOwner() + "." + h.getName() + h.getDesc());
        }
    }

    private ShieldPlan verifyReadOnlyNonEscaping(Context context, InitMatch init) {
        var ownerName = init.owner().name();
        var fieldName = init.field().name();
        var fieldDesc = init.field().desc();
        int expectedLoadOp = init.isByte() ? BALOAD : IALOAD;

        var sites = new ArrayList<AccessSite>();
        var cachedLocals = new ArrayList<CachedLocalSite>();

        var allClasses = new ArrayList<JClass>(context.jarClasses());
        allClasses.addAll(context.artificials().values());

        for (var clazz : allClasses) {
            for (var method : clazz.methods()) {
                var gets = new ArrayList<FieldInsnNode>();
                for (var insn : method.insns()) {
                    if (insn instanceof FieldInsnNode fi
                            && fi.owner.equals(ownerName)
                            && fi.name.equals(fieldName)
                            && fi.desc.equals(fieldDesc)) {
                        if (fi.getOpcode() == PUTSTATIC) {
                            if (fi != init.putStatic())
                                return null;
                        } else if (fi.getOpcode() == GETSTATIC) {
                            if (clazz != init.owner() && !isPureClinit(context, init.owner()))
                                return null;
                            gets.add(fi);
                        } else {
                            return null;
                        }
                    }
                }

                if (gets.isEmpty())
                    continue;

                Frame<SourceValue>[] frames;
                try {
                    frames = new Analyzer<>(new SourceInterpreter()).analyze(clazz.name(), method.core());
                } catch (Exception e) {
                    return null;
                }

                var insns = method.insns().toArray();
                for (var getInsn : gets) {
                    var consumers = findConsumers(insns, frames, getInsn);
                    if (consumers.size() != 1)
                        return null;

                    var consumer = consumers.get(0);
                    int op = consumer.getOpcode();
                    if (op == ARRAYLENGTH) {
                        var f = frames[method.insns().indexOf(consumer)];
                        if (!isSingletonSource(f.getStack(f.getStackSize() - 1), getInsn))
                            return null;
                        sites.add(new AccessSite(method, getInsn, consumer, true));
                    } else if (op == expectedLoadOp) {
                        var f = frames[method.insns().indexOf(consumer)];
                        int ss = f.getStackSize();
                        if (!isSingletonSource(f.getStack(ss - 2), getInsn))
                            return null;
                        if (f.getStack(ss - 1).insns.contains(getInsn))
                            return null;
                        sites.add(new AccessSite(method, getInsn, consumer, false));
                    } else if (op == ASTORE && consumer instanceof VarInsnNode astore) {
                        int slot = astore.var;
                        var loads = findLoadsReachingFrom(insns, frames, slot, astore);
                        if (loads == null || loads.isEmpty())
                            return null;
                        for (var aload : loads) {
                            var loadConsumers = findConsumers(insns, frames, aload);
                            if (loadConsumers.size() != 1)
                                return null;
                            var lc = loadConsumers.get(0);
                            var lf = frames[method.insns().indexOf(lc)];
                            int lop = lc.getOpcode();
                            if (lop == ARRAYLENGTH) {
                                if (!isSingletonSource(lf.getStack(lf.getStackSize() - 1), aload))
                                    return null;
                                sites.add(new AccessSite(method, aload, lc, true));
                            } else if (lop == expectedLoadOp) {
                                int ss = lf.getStackSize();
                                if (!isSingletonSource(lf.getStack(ss - 2), aload))
                                    return null;
                                if (lf.getStack(ss - 1).insns.contains(aload))
                                    return null;
                                sites.add(new AccessSite(method, aload, lc, false));
                            } else {
                                return null;
                            }
                        }
                        cachedLocals.add(new CachedLocalSite(method, getInsn, astore));
                    } else {
                        return null;
                    }
                }
            }
        }

        if (sites.isEmpty())
            return null;

        return new ShieldPlan(init, sites, cachedLocals);
    }

    private static boolean isPureClinit(Context context, JClass clazz) {
        var clinitOpt = clazz.findMethod("<clinit>", "()V");
        if (clinitOpt.isEmpty()) return true;
        for (var insn : clinitOpt.get().insns()) {
            if (insn instanceof MethodInsnNode) {
                if (!context.properties().get(insn).has(Property.IGNORE_REF_OBFUSCATION))
                    return false;
            }
            if (insn instanceof InvokeDynamicInsnNode)
                return false;
            if (insn instanceof FieldInsnNode fi && fi.getOpcode() == PUTSTATIC && !fi.owner.equals(clazz.name()))
                return false;
        }
        return true;
    }

    private static List<VarInsnNode> findLoadsReachingFrom(
            AbstractInsnNode[] insns,
            Frame<SourceValue>[] frames,
            int slot,
            VarInsnNode astore
    ) {
        var out = new ArrayList<VarInsnNode>();
        for (int i = 0; i < insns.length; i++) {
            if (insns[i] instanceof VarInsnNode v && v.var == slot) {
                var f = frames[i];
                if (f == null || slot >= f.getLocals()) continue;
                var sv = f.getLocal(slot);
                if (sv == null || sv.insns == null || !sv.insns.contains(astore))
                    continue;
                if (v.getOpcode() != ALOAD)
                    continue;
                if (sv.insns.size() != 1)
                    return null;
                out.add(v);
            }
        }
        return out;
    }

    private static boolean isSingletonSource(SourceValue sv, AbstractInsnNode expected) {
        return sv != null && sv.insns != null && sv.insns.size() == 1 && sv.insns.contains(expected);
    }

    private static List<AbstractInsnNode> findConsumers(
            AbstractInsnNode[] insns,
            Frame<SourceValue>[] frames,
            AbstractInsnNode producer
    ) {
        var consumers = new ArrayList<AbstractInsnNode>();
        for (int i = 0; i < insns.length; i++) {
            var insn = insns[i];
            int op = insn.getOpcode();
            if (op < 0) continue;
            var frame = frames[i];
            if (frame == null) continue;
            int popCount = stackPopCount(insn);
            if (popCount <= 0) continue;
            int ss = frame.getStackSize();
            for (int k = 1; k <= Math.min(popCount, ss); k++) {
                var sv = frame.getStack(ss - k);
                if (sv != null && sv.insns != null && sv.insns.contains(producer)) {
                    consumers.add(insn);
                    break;
                }
            }
        }
        return consumers;
    }

    private static int stackPopCount(AbstractInsnNode insn) {
        int op = insn.getOpcode();
        return switch (op) {
            case NOP, ACONST_NULL, ICONST_M1, ICONST_0, ICONST_1, ICONST_2, ICONST_3, ICONST_4, ICONST_5,
                 LCONST_0, LCONST_1, FCONST_0, FCONST_1, FCONST_2, DCONST_0, DCONST_1,
                 BIPUSH, SIPUSH, LDC, ILOAD, LLOAD, FLOAD, DLOAD, ALOAD,
                 GETSTATIC, NEW, GOTO, JSR, RET, RETURN, IINC -> 0;
            case ISTORE, LSTORE, FSTORE, DSTORE, ASTORE, POP, POP2, DUP, DUP_X1, DUP_X2, DUP2, DUP2_X1, DUP2_X2,
                 INEG, LNEG, FNEG, DNEG, I2L, I2F, I2D, L2I, L2F, L2D, F2I, F2L, F2D, D2I, D2L, D2F,
                 I2B, I2C, I2S, IFEQ, IFNE, IFLT, IFGE, IFGT, IFLE, IFNULL, IFNONNULL,
                 TABLESWITCH, LOOKUPSWITCH, IRETURN, LRETURN, FRETURN, DRETURN, ARETURN,
                 PUTSTATIC, GETFIELD, NEWARRAY, ANEWARRAY, ARRAYLENGTH, ATHROW, CHECKCAST, INSTANCEOF,
                 MONITORENTER, MONITOREXIT -> (op == DUP_X1 || op == SWAP ? 2 : (op == DUP_X2 || op == DUP2_X1 ? 3 : (op == DUP2_X2 ? 4 : (op == POP2 || op == DUP2 ? 2 : 1))));
            case SWAP, IALOAD, LALOAD, FALOAD, DALOAD, AALOAD, BALOAD, CALOAD, SALOAD,
                 IADD, LADD, FADD, DADD, ISUB, LSUB, FSUB, DSUB, IMUL, LMUL, FMUL, DMUL,
                 IDIV, LDIV, FDIV, DDIV, IREM, LREM, FREM, DREM,
                 ISHL, LSHL, ISHR, LSHR, IUSHR, LUSHR, IAND, LAND, IOR, LOR, IXOR, LXOR,
                 LCMP, FCMPL, FCMPG, DCMPL, DCMPG,
                 IF_ICMPEQ, IF_ICMPNE, IF_ICMPLT, IF_ICMPGE, IF_ICMPGT, IF_ICMPLE, IF_ACMPEQ, IF_ACMPNE,
                 PUTFIELD -> 2;
            case IASTORE, LASTORE, FASTORE, DASTORE, AASTORE, BASTORE, CASTORE, SASTORE -> 3;
            case INVOKEVIRTUAL, INVOKESPECIAL, INVOKEINTERFACE ->
                    Type.getArgumentTypes(((MethodInsnNode) insn).desc).length + 1;
            case INVOKESTATIC ->
                    Type.getArgumentTypes(((MethodInsnNode) insn).desc).length;
            case INVOKEDYNAMIC ->
                    Type.getArgumentTypes(((InvokeDynamicInsnNode) insn).desc).length;
            case MULTIANEWARRAY ->
                    ((MultiANewArrayInsnNode) insn).dims;
            default -> 4;
        };
    }
}
