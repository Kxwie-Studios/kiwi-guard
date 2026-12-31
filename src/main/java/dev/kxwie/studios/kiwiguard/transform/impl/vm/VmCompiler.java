package dev.kxwie.studios.kiwiguard.transform.impl.vm;

import dev.kxwie.studios.kiwiguard.analysis.interpreter.SimpleFrame;
import dev.kxwie.studios.kiwiguard.analysis.interpreter.SimpleValue;
import dev.kxwie.studios.kiwiguard.context.Context;
import dev.kxwie.studios.kiwiguard.tree.impl.JClass;
import dev.kxwie.studios.kiwiguard.tree.impl.JMethod;
import org.objectweb.asm.Opcodes;
import org.objectweb.asm.Type;
import org.objectweb.asm.tree.*;

import java.util.*;

public final class VmCompiler implements Opcodes {
    private static final Set<String> CALLER_SENSITIVE_OWNERS = Set.of(
            "java/lang/Class",
            "java/lang/invoke/MethodHandles",
            "java/lang/invoke/MethodHandle",
            "java/lang/invoke/VarHandle",
            "java/util/ServiceLoader",
            "java/util/ResourceBundle",
            "java/sql/DriverManager",
            "java/lang/Runtime",
            "java/lang/StackWalker",
            "java/lang/reflect/Method",
            "java/lang/reflect/Field",
            "java/lang/reflect/Constructor"
    );

    public record CompiledMethod(
            int methodToken,
            int initialRk,
            int numRegs,
            int[] encryptedCode,
            List<SwitchTableEntry> switches
    ) {}

    public record SwitchTableEntry(
            int globalId,
            int[] keys,
            int[] targetPcs,
            int[] targetRks,
            int defaultPc,
            int defaultRk
    ) {}

    public record MemberSpec(
            int kind,
            String owner,
            String name,
            String desc
    ) {}

    public static final class Pool {
        public final List<String> strings = new ArrayList<>();
        public final Map<String, Integer> stringMap = new HashMap<>();
        public final List<String> classes = new ArrayList<>();
        public final Map<String, Integer> classMap = new HashMap<>();
        public final List<MemberSpec> members = new ArrayList<>();
        public final Map<MemberSpec, Integer> memberMap = new HashMap<>();
        public final List<SwitchTableEntry> switches = new ArrayList<>();

        public int addString(String s) {
            return stringMap.computeIfAbsent(s, k -> {
                int idx = strings.size();
                strings.add(k);
                return idx;
            });
        }

        public int addClass(String internalOrDesc) {
            String normalized = internalOrDesc.startsWith("[")
                    ? internalOrDesc.replace('/', '.')
                    : internalOrDesc.replace('/', '.');
            return classMap.computeIfAbsent(normalized, k -> {
                int idx = classes.size();
                classes.add(k);
                return idx;
            });
        }

        public int addMember(int kind, String owner, String name, String desc) {
            var spec = new MemberSpec(kind, owner.replace('/', '.'), name, desc);
            return memberMap.computeIfAbsent(spec, k -> {
                int idx = members.size();
                members.add(k);
                return idx;
            });
        }
    }

    private sealed interface Ir {
        int wordCount();
    }

    private record IrWords(int[] words) implements Ir {
        @Override public int wordCount() { return words.length; }
    }

    private record IrLabel(LabelNode label) implements Ir {
        @Override public int wordCount() { return 0; }
    }

    private record IrRekey(LabelNode targetLabel) implements Ir {
        @Override public int wordCount() { return 2; }
    }

    private record IrJmp(int opcode, LabelNode target) implements Ir {
        @Override public int wordCount() { return 3; }
    }

    private record IrBr1(int opcode, int cond, int src, LabelNode target) implements Ir {
        @Override public int wordCount() { return 5; }
    }

    private record IrBr2(int opcode, int cond, int a, int b, LabelNode target) implements Ir {
        @Override public int wordCount() { return 6; }
    }

    private record IrBrNull(int opcode, int isNonNull, int src, LabelNode target) implements Ir {
        @Override public int wordCount() { return 5; }
    }

    private record IrBrRef(int opcode, int isNe, int a, int b, LabelNode target) implements Ir {
        @Override public int wordCount() { return 6; }
    }

    private record IrSwitch(int opcode, int src, int switchId, int[] keys, LabelNode[] labels, LabelNode dflt) implements Ir {
        @Override public int wordCount() { return 3; }
    }

    private VmCompiler() {}

    public static CompiledMethod compile(
            Context context,
            JClass clazz,
            JMethod method,
            VmIsa isa,
            Pool pool,
            Random rng
    ) {
        if (!method.traps().isEmpty() || method.isSynchronized() || method.isAbstract() || method.isNative())
            return null;
        if (method.isSpecial())
            return null;

        for (var arg : method.args()) {
            if (arg.getSort() == Type.FLOAT || arg.getSort() == Type.DOUBLE)
                return null;
        }
        var retType = method.returnType();
        if (retType.getSort() == Type.FLOAT || retType.getSort() == Type.DOUBLE)
            return null;

        var frames = method.frames(context);
        if (frames == null)
            return null;

        var insns = method.insns().toArray();
        int maxLocals = computeMaxLocals(method, insns);
        int maxStack = 0;
        for (var insn : insns) {
            var f = frames.get(insn);
            if (f != null) {
                maxStack = Math.max(maxStack, f.getStackSize());
            }
        }
        int scratch0 = maxLocals + maxStack + 1;
        int scratch1 = scratch0 + 1;
        int numRegs = scratch1 + 1;

        var referencedLabels = collectReferencedLabels(insns);
        for (var lbl : referencedLabels) {
            var f = frames.get(lbl);
            if (f == null) continue;
            for (int i = 0; i < f.getLocals(); i++) {
                var v = f.getLocal(i);
                if (v != null && v.uninitializedInsn() != null)
                    return null;
            }
            for (int i = 0; i < f.getStackSize(); i++) {
                var v = f.getStack(i);
                if (v != null && v.uninitializedInsn() != null)
                    return null;
            }
        }

        var tempPoolStrings = new ArrayList<String>();
        var tempPoolClasses = new ArrayList<String>();
        var tempPoolMembers = new ArrayList<MemberSpec>();
        var ir = new ArrayList<Ir>();
        var localSwitchCount = new int[]{0};

        boolean prevCanFallThrough = false;

        for (var insn : insns) {
            if (insn instanceof LabelNode lbl) {
                if (referencedLabels.contains(lbl)) {
                    if (prevCanFallThrough) {
                        ir.add(new IrRekey(lbl));
                    }
                    ir.add(new IrLabel(lbl));
                }
                continue;
            }
            if (insn instanceof LineNumberNode || insn instanceof FrameNode)
                continue;

            var frame = frames.get(insn);
            if (frame == null)
                continue;

            int op = insn.getOpcode();
            if (op < 0)
                continue;

            int d = frame.getStackSize();
            boolean terminates = false;

            switch (op) {
                case NOP -> {}
                case ACONST_NULL -> ir.add(w(isa.opLdNull, maxLocals + d));
                case ICONST_M1, ICONST_0, ICONST_1, ICONST_2, ICONST_3, ICONST_4, ICONST_5 ->
                        ir.add(w(isa.opLdi, maxLocals + d, op - ICONST_0));
                case BIPUSH, SIPUSH ->
                        ir.add(w(isa.opLdi, maxLocals + d, ((IntInsnNode) insn).operand));
                case LCONST_0, LCONST_1 -> {
                    long lv = op - LCONST_0;
                    ir.add(w(isa.opLdl, maxLocals + d, (int) lv, (int) (lv >>> 32)));
                }
                case LDC -> {
                    var cst = ((LdcInsnNode) insn).cst;
                    if (cst instanceof Integer iv) {
                        ir.add(w(isa.opLdi, maxLocals + d, iv));
                    } else if (cst instanceof Long lv) {
                        ir.add(w(isa.opLdl, maxLocals + d, (int) (long) lv, (int) (lv >>> 32)));
                    } else if (cst instanceof String sv) {
                        int idx = tempPoolStrings.size();
                        tempPoolStrings.add(sv);
                        ir.add(w(isa.opLdStr, maxLocals + d, -(idx + 1)));
                    } else if (cst instanceof Type tv && (tv.getSort() == Type.OBJECT || tv.getSort() == Type.ARRAY)) {
                        int idx = tempPoolClasses.size();
                        tempPoolClasses.add(tv.getSort() == Type.ARRAY ? tv.getDescriptor() : tv.getInternalName());
                        ir.add(w(isa.opLdCls, maxLocals + d, -(idx + 1)));
                    } else {
                        return null;
                    }
                }
                case ILOAD, LLOAD -> {
                    int slot = ((VarInsnNode) insn).var;
                    ir.add(w(isa.opPmov, maxLocals + d, slot));
                }
                case ALOAD -> {
                    int slot = ((VarInsnNode) insn).var;
                    ir.add(w(isa.opRmov, maxLocals + d, slot));
                }
                case ISTORE, LSTORE -> {
                    int slot = ((VarInsnNode) insn).var;
                    ir.add(w(isa.opPmov, slot, maxLocals + d - 1));
                }
                case ASTORE -> {
                    int slot = ((VarInsnNode) insn).var;
                    if (frame.getStack(d - 1).uninitializedInsn() != null)
                        return null;
                    ir.add(w(isa.opRmov, slot, maxLocals + d - 1));
                }
                case POP, POP2 -> {}
                case DUP -> {
                    var top = frame.getStack(d - 1);
                    if (top.uninitializedInsn() == null) {
                        emitMove(ir, isa, maxLocals + d, maxLocals + d - 1, top.isReference());
                    }
                }
                case DUP_X1 -> {
                    var v1 = frame.getStack(d - 1);
                    var v2 = frame.getStack(d - 2);
                    if (v1.uninitializedInsn() != null || v2.uninitializedInsn() != null) return null;
                    emitMove(ir, isa, maxLocals + d, maxLocals + d - 1, v1.isReference());
                    emitMove(ir, isa, maxLocals + d - 1, maxLocals + d - 2, v2.isReference());
                    emitMove(ir, isa, maxLocals + d - 2, maxLocals + d, v1.isReference());
                }
                case DUP_X2 -> {
                    var v1 = frame.getStack(d - 1);
                    var v2 = frame.getStack(d - 2);
                    if (v1.uninitializedInsn() != null || v2.uninitializedInsn() != null) return null;
                    if (v2.getSize() == 2) {
                        emitMove(ir, isa, maxLocals + d, maxLocals + d - 1, v1.isReference());
                        emitMove(ir, isa, maxLocals + d - 1, maxLocals + d - 2, v2.isReference());
                        emitMove(ir, isa, maxLocals + d - 2, maxLocals + d, v1.isReference());
                    } else {
                        var v3 = frame.getStack(d - 3);
                        if (v3.uninitializedInsn() != null) return null;
                        emitMove(ir, isa, maxLocals + d, maxLocals + d - 1, v1.isReference());
                        emitMove(ir, isa, maxLocals + d - 1, maxLocals + d - 2, v2.isReference());
                        emitMove(ir, isa, maxLocals + d - 2, maxLocals + d - 3, v3.isReference());
                        emitMove(ir, isa, maxLocals + d - 3, maxLocals + d, v1.isReference());
                    }
                }
                case DUP2 -> {
                    var v1 = frame.getStack(d - 1);
                    if (v1.uninitializedInsn() != null) return null;
                    if (v1.getSize() == 2) {
                        emitMove(ir, isa, maxLocals + d, maxLocals + d - 1, v1.isReference());
                    } else {
                        var v2 = frame.getStack(d - 2);
                        if (v2.uninitializedInsn() != null) return null;
                        emitMove(ir, isa, maxLocals + d, maxLocals + d - 2, v2.isReference());
                        emitMove(ir, isa, maxLocals + d + 1, maxLocals + d - 1, v1.isReference());
                    }
                }
                case SWAP -> {
                    var v1 = frame.getStack(d - 1);
                    var v2 = frame.getStack(d - 2);
                    if (v1.uninitializedInsn() != null || v2.uninitializedInsn() != null) return null;
                    emitMove(ir, isa, scratch0, maxLocals + d - 1, v1.isReference());
                    emitMove(ir, isa, maxLocals + d - 1, maxLocals + d - 2, v2.isReference());
                    emitMove(ir, isa, maxLocals + d - 2, scratch0, v1.isReference());
                }
                case IINC -> {
                    var inc = (IincInsnNode) insn;
                    ir.add(w(isa.opIinc, inc.var, inc.incr));
                }
                case IADD -> ir.add(w(isa.pick(isa.opIadd, rng), maxLocals + d - 2, maxLocals + d - 2, maxLocals + d - 1));
                case ISUB -> ir.add(w(isa.pick(isa.opIsub, rng), maxLocals + d - 2, maxLocals + d - 2, maxLocals + d - 1));
                case IMUL -> ir.add(w(isa.pick(isa.opImul, rng), maxLocals + d - 2, maxLocals + d - 2, maxLocals + d - 1));
                case IDIV -> ir.add(w(isa.pick(isa.opIdiv, rng), maxLocals + d - 2, maxLocals + d - 2, maxLocals + d - 1));
                case IREM -> ir.add(w(isa.pick(isa.opIrem, rng), maxLocals + d - 2, maxLocals + d - 2, maxLocals + d - 1));
                case IXOR -> ir.add(w(isa.pick(isa.opIxor, rng), maxLocals + d - 2, maxLocals + d - 2, maxLocals + d - 1));
                case IAND -> ir.add(w(isa.pick(isa.opIand, rng), maxLocals + d - 2, maxLocals + d - 2, maxLocals + d - 1));
                case IOR  -> ir.add(w(isa.pick(isa.opIor, rng),  maxLocals + d - 2, maxLocals + d - 2, maxLocals + d - 1));
                case ISHL -> ir.add(w(isa.pick(isa.opIshl, rng), maxLocals + d - 2, maxLocals + d - 2, maxLocals + d - 1));
                case ISHR -> ir.add(w(isa.pick(isa.opIshr, rng), maxLocals + d - 2, maxLocals + d - 2, maxLocals + d - 1));
                case IUSHR -> ir.add(w(isa.pick(isa.opIushr, rng), maxLocals + d - 2, maxLocals + d - 2, maxLocals + d - 1));
                case INEG -> ir.add(w(isa.pick(isa.opIneg, rng), maxLocals + d - 1, maxLocals + d - 1));

                case LADD -> ir.add(w(isa.pick(isa.opLadd, rng), maxLocals + d - 2, maxLocals + d - 2, maxLocals + d - 1));
                case LSUB -> ir.add(w(isa.pick(isa.opLsub, rng), maxLocals + d - 2, maxLocals + d - 2, maxLocals + d - 1));
                case LMUL -> ir.add(w(isa.pick(isa.opLmul, rng), maxLocals + d - 2, maxLocals + d - 2, maxLocals + d - 1));
                case LDIV -> ir.add(w(isa.pick(isa.opLdiv, rng), maxLocals + d - 2, maxLocals + d - 2, maxLocals + d - 1));
                case LREM -> ir.add(w(isa.pick(isa.opLrem, rng), maxLocals + d - 2, maxLocals + d - 2, maxLocals + d - 1));
                case LXOR -> ir.add(w(isa.pick(isa.opLxor, rng), maxLocals + d - 2, maxLocals + d - 2, maxLocals + d - 1));
                case LAND -> ir.add(w(isa.pick(isa.opLand, rng), maxLocals + d - 2, maxLocals + d - 2, maxLocals + d - 1));
                case LOR  -> ir.add(w(isa.pick(isa.opLor, rng),  maxLocals + d - 2, maxLocals + d - 2, maxLocals + d - 1));
                case LSHL -> ir.add(w(isa.pick(isa.opLshl, rng), maxLocals + d - 2, maxLocals + d - 2, maxLocals + d - 1));
                case LSHR -> ir.add(w(isa.pick(isa.opLshr, rng), maxLocals + d - 2, maxLocals + d - 2, maxLocals + d - 1));
                case LUSHR -> ir.add(w(isa.pick(isa.opLushr, rng), maxLocals + d - 2, maxLocals + d - 2, maxLocals + d - 1));
                case LNEG -> ir.add(w(isa.pick(isa.opLneg, rng), maxLocals + d - 1, maxLocals + d - 1));
                case LCMP -> ir.add(w(isa.opLcmp, maxLocals + d - 2, maxLocals + d - 2, maxLocals + d - 1));

                case I2L -> ir.add(w(isa.opConv, 0, maxLocals + d - 1, maxLocals + d - 1));
                case L2I -> ir.add(w(isa.opConv, 1, maxLocals + d - 1, maxLocals + d - 1));
                case I2B -> ir.add(w(isa.opConv, 2, maxLocals + d - 1, maxLocals + d - 1));
                case I2C -> ir.add(w(isa.opConv, 3, maxLocals + d - 1, maxLocals + d - 1));
                case I2S -> ir.add(w(isa.opConv, 4, maxLocals + d - 1, maxLocals + d - 1));

                case NEWARRAY -> {
                    int atype = ((IntInsnNode) insn).operand;
                    if (atype == T_FLOAT || atype == T_DOUBLE) return null;
                    ir.add(w(isa.opNewArr, atype, maxLocals + d - 1, maxLocals + d - 1));
                }
                case ANEWARRAY -> {
                    int idx = tempPoolClasses.size();
                    tempPoolClasses.add(((TypeInsnNode) insn).desc);
                    ir.add(w(isa.opANewArr, -(idx + 1), maxLocals + d - 1, maxLocals + d - 1));
                }
                case ARRAYLENGTH -> ir.add(w(isa.opArrLen, maxLocals + d - 1, maxLocals + d - 1));
                case IALOAD -> ir.add(w(isa.opPALoad, 0, maxLocals + d - 2, maxLocals + d - 2, maxLocals + d - 1));
                case BALOAD -> ir.add(w(isa.opPALoad, 1, maxLocals + d - 2, maxLocals + d - 2, maxLocals + d - 1));
                case CALOAD -> ir.add(w(isa.opPALoad, 2, maxLocals + d - 2, maxLocals + d - 2, maxLocals + d - 1));
                case SALOAD -> ir.add(w(isa.opPALoad, 3, maxLocals + d - 2, maxLocals + d - 2, maxLocals + d - 1));
                case LALOAD -> ir.add(w(isa.opPALoad, 4, maxLocals + d - 2, maxLocals + d - 2, maxLocals + d - 1));
                case AALOAD -> ir.add(w(isa.opAALoad, maxLocals + d - 2, maxLocals + d - 2, maxLocals + d - 1));

                case IASTORE -> ir.add(w(isa.opPAStore, 0, maxLocals + d - 3, maxLocals + d - 2, maxLocals + d - 1));
                case BASTORE -> ir.add(w(isa.opPAStore, 1, maxLocals + d - 3, maxLocals + d - 2, maxLocals + d - 1));
                case CASTORE -> ir.add(w(isa.opPAStore, 2, maxLocals + d - 3, maxLocals + d - 2, maxLocals + d - 1));
                case SASTORE -> ir.add(w(isa.opPAStore, 3, maxLocals + d - 3, maxLocals + d - 2, maxLocals + d - 1));
                case LASTORE -> ir.add(w(isa.opPAStore, 4, maxLocals + d - 3, maxLocals + d - 2, maxLocals + d - 1));
                case AASTORE -> ir.add(w(isa.opAAStore, maxLocals + d - 3, maxLocals + d - 2, maxLocals + d - 1));

                case GOTO -> {
                    ir.add(new IrJmp(isa.opJmp, ((JumpInsnNode) insn).label));
                    terminates = true;
                }
                case IFEQ, IFNE, IFLT, IFGE, IFGT, IFLE ->
                        ir.add(new IrBr1(isa.opBr1, op - IFEQ, maxLocals + d - 1, ((JumpInsnNode) insn).label));
                case IF_ICMPEQ, IF_ICMPNE, IF_ICMPLT, IF_ICMPGE, IF_ICMPGT, IF_ICMPLE ->
                        ir.add(new IrBr2(isa.opBr2, op - IF_ICMPEQ, maxLocals + d - 2, maxLocals + d - 1, ((JumpInsnNode) insn).label));
                case IFNULL, IFNONNULL ->
                        ir.add(new IrBrNull(isa.opBrNull, op == IFNONNULL ? 1 : 0, maxLocals + d - 1, ((JumpInsnNode) insn).label));
                case IF_ACMPEQ, IF_ACMPNE ->
                        ir.add(new IrBrRef(isa.opBrRef, op == IF_ACMPNE ? 1 : 0, maxLocals + d - 2, maxLocals + d - 1, ((JumpInsnNode) insn).label));

                case TABLESWITCH -> {
                    var ts = (TableSwitchInsnNode) insn;
                    int cnt = ts.labels.size();
                    int[] keys = new int[cnt];
                    LabelNode[] labels = new LabelNode[cnt];
                    for (int k = 0; k < cnt; k++) {
                        keys[k] = ts.min + k;
                        labels[k] = ts.labels.get(k);
                    }
                    ir.add(new IrSwitch(isa.opSwitch, maxLocals + d - 1, localSwitchCount[0]++, keys, labels, ts.dflt));
                    terminates = true;
                }
                case LOOKUPSWITCH -> {
                    var ls = (LookupSwitchInsnNode) insn;
                    int cnt = ls.keys.size();
                    int[] keys = new int[cnt];
                    LabelNode[] labels = new LabelNode[cnt];
                    for (int k = 0; k < cnt; k++) {
                        keys[k] = ls.keys.get(k);
                        labels[k] = ls.labels.get(k);
                    }
                    ir.add(new IrSwitch(isa.opSwitch, maxLocals + d - 1, localSwitchCount[0]++, keys, labels, ls.dflt));
                    terminates = true;
                }
                case CHECKCAST -> {
                    int idx = tempPoolClasses.size();
                    tempPoolClasses.add(((TypeInsnNode) insn).desc);
                    ir.add(w(isa.opCast, maxLocals + d - 1, -(idx + 1)));
                }
                case INSTANCEOF -> {
                    int idx = tempPoolClasses.size();
                    tempPoolClasses.add(((TypeInsnNode) insn).desc);
                    ir.add(w(isa.opInstOf, maxLocals + d - 1, maxLocals + d - 1, -(idx + 1)));
                }
                case NEW -> {}
                case GETSTATIC, PUTSTATIC, GETFIELD, PUTFIELD -> {
                    var fi = (FieldInsnNode) insn;
                    var fType = Type.getType(fi.desc);
                    if (fType.getSort() == Type.FLOAT || fType.getSort() == Type.DOUBLE) return null;
                    if (fi.owner.startsWith("[")) return null;
                    int kind = switch (op) {
                        case GETSTATIC -> 4;
                        case PUTSTATIC -> 5;
                        case GETFIELD -> 6;
                        default -> 7;
                    };
                    int argBase = switch (op) {
                        case GETSTATIC -> maxLocals + d;
                        case PUTSTATIC, GETFIELD -> maxLocals + d - 1;
                        default -> maxLocals + d - 2;
                    };
                    int dstReg = (op == GETSTATIC) ? (maxLocals + d) : (op == GETFIELD ? maxLocals + d - 1 : scratch0);
                    int idx = tempPoolMembers.size();
                    tempPoolMembers.add(new MemberSpec(kind, fi.owner, fi.name, fi.desc));
                    ir.add(w(isa.opCall, -(idx + 1), argBase, dstReg));
                }
                case INVOKESTATIC, INVOKEVIRTUAL, INVOKEINTERFACE, INVOKESPECIAL -> {
                    var mi = (MethodInsnNode) insn;
                    if (mi.owner.startsWith("[") || CALLER_SENSITIVE_OWNERS.contains(mi.owner))
                        return null;
                    if ("java/lang/System".equals(mi.owner)
                            && ("load".equals(mi.name) || "loadLibrary".equals(mi.name)))
                        return null;
                    var mt = Type.getMethodType(mi.desc);
                    if (mt.getReturnType().getSort() == Type.FLOAT || mt.getReturnType().getSort() == Type.DOUBLE)
                        return null;
                    for (var at : mt.getArgumentTypes()) {
                        if (at.getSort() == Type.FLOAT || at.getSort() == Type.DOUBLE)
                            return null;
                    }
                    int argCount = mt.getArgumentTypes().length;
                    if (op == INVOKESPECIAL && mi.name.equals("<init>")) {
                        var recvVal = frame.getStack(d - argCount - 1);
                        if (recvVal == null || recvVal.uninitializedInsn() == null)
                            return null;
                        int uninitCount = countMatchingUninit(frame, recvVal);
                        int dstReg;
                        if (uninitCount == 1) {
                            dstReg = scratch0;
                        } else if (uninitCount == 2
                                && d - argCount - 2 >= 0
                                && recvVal.equals(frame.getStack(d - argCount - 2))) {
                            dstReg = maxLocals + d - argCount - 2;
                        } else {
                            return null;
                        }
                        int idx = tempPoolMembers.size();
                        tempPoolMembers.add(new MemberSpec(3, mi.owner, mi.name, mi.desc));
                        ir.add(w(isa.opCall, -(idx + 1), maxLocals + d - argCount, dstReg));
                    } else if (op == INVOKESPECIAL) {
                        if (!mi.owner.equals(clazz.name()))
                            return null;
                        int argBase = maxLocals + d - argCount - 1;
                        int idx = tempPoolMembers.size();
                        tempPoolMembers.add(new MemberSpec(2, mi.owner, mi.name, mi.desc));
                        ir.add(w(isa.opCall, -(idx + 1), argBase, argBase));
                    } else if (op == INVOKESTATIC) {
                        int argBase = maxLocals + d - argCount;
                        int idx = tempPoolMembers.size();
                        tempPoolMembers.add(new MemberSpec(0, mi.owner, mi.name, mi.desc));
                        ir.add(w(isa.opCall, -(idx + 1), argBase, argBase));
                    } else {
                        int argBase = maxLocals + d - argCount - 1;
                        boolean isPrivSame = false;
                        if (mi.owner.equals(clazz.name())) {
                            var targetOpt = clazz.findMethod(mi.name, mi.desc);
                            if (targetOpt.isPresent() && targetOpt.get().isPrivate()) {
                                isPrivSame = true;
                            }
                        }
                        int kind = isPrivSame ? 2 : 1;
                        int idx = tempPoolMembers.size();
                        tempPoolMembers.add(new MemberSpec(kind, mi.owner, mi.name, mi.desc));
                        ir.add(w(isa.opCall, -(idx + 1), argBase, argBase));
                    }
                }
                case RETURN -> {
                    ir.add(w(isa.opRetV));
                    terminates = true;
                }
                case IRETURN, LRETURN -> {
                    ir.add(w(isa.opRetP, maxLocals + d - 1));
                    terminates = true;
                }
                case ARETURN -> {
                    ir.add(w(isa.opRetR, maxLocals + d - 1));
                    terminates = true;
                }
                case ATHROW -> {
                    ir.add(w(isa.opThrow, maxLocals + d - 1));
                    terminates = true;
                }
                default -> {
                    return null;
                }
            }

            prevCanFallThrough = !terminates;
        }

        if (ir.isEmpty())
            return null;

        ir = fuseSuperinstructions(ir, isa);

        var strRemap = new int[tempPoolStrings.size()];
        for (int i = 0; i < tempPoolStrings.size(); i++) {
            strRemap[i] = pool.addString(tempPoolStrings.get(i));
        }
        var clsRemap = new int[tempPoolClasses.size()];
        for (int i = 0; i < tempPoolClasses.size(); i++) {
            clsRemap[i] = pool.addClass(tempPoolClasses.get(i));
        }
        var memRemap = new int[tempPoolMembers.size()];
        for (int i = 0; i < tempPoolMembers.size(); i++) {
            var m = tempPoolMembers.get(i);
            memRemap[i] = pool.addMember(m.kind(), m.owner(), m.name(), m.desc());
        }

        var labelPc = new HashMap<LabelNode, Integer>();
        var labelRk = new HashMap<LabelNode, Integer>();
        var pcRk = new HashMap<Integer, Integer>();
        int totalWords = 0;
        for (var node : ir) {
            if (node instanceof IrLabel il) {
                labelPc.put(il.label(), totalWords);
                int assignedRk = pcRk.computeIfAbsent(totalWords, k -> rng.nextInt());
                labelRk.put(il.label(), assignedRk);
            } else {
                totalWords += node.wordCount();
            }
        }

        int switchBaseId = pool.switches.size();
        int initialRk = pcRk.getOrDefault(0, rng.nextInt());
        int methodToken = rng.nextInt();
        int[] plain = new int[totalWords];
        int pc = 0;
        var builtSwitches = new ArrayList<SwitchTableEntry>();

        for (var node : ir) {
            if (node instanceof IrLabel) {
                continue;
            } else if (node instanceof IrWords iw) {
                int[] arr = iw.words();
                int op = arr[0];
                plain[pc++] = op;
                for (int k = 1; k < arr.length; k++) {
                    int val = arr[k];
                    if (val < 0) {
                        int idx = -val - 1;
                        if (op == isa.opLdStr && k == 2) {
                            val = strRemap[idx];
                        } else if ((op == isa.opLdCls && k == 2)
                                || (op == isa.opANewArr && k == 1)
                                || (op == isa.opCast && k == 2)
                                || (op == isa.opInstOf && k == 3)) {
                            val = clsRemap[idx];
                        } else if (op == isa.opCall && k == 1) {
                            val = memRemap[idx];
                        }
                    }
                    plain[pc++] = val;
                }
            } else if (node instanceof IrRekey rkNode) {
                Integer targetRk = labelRk.get(rkNode.targetLabel());
                if (targetRk == null) return null;
                plain[pc++] = isa.opRekey;
                plain[pc++] = targetRk;
            } else if (node instanceof IrJmp jmp) {
                Integer tPc = labelPc.get(jmp.target());
                Integer tRk = labelRk.get(jmp.target());
                if (tPc == null || tRk == null) return null;
                plain[pc++] = jmp.opcode();
                plain[pc++] = tPc;
                plain[pc++] = tRk;
            } else if (node instanceof IrBr1 b1) {
                Integer tPc = labelPc.get(b1.target());
                Integer tRk = labelRk.get(b1.target());
                if (tPc == null || tRk == null) return null;
                plain[pc++] = b1.opcode();
                plain[pc++] = b1.cond();
                plain[pc++] = b1.src();
                plain[pc++] = tPc;
                plain[pc++] = tRk;
            } else if (node instanceof IrBr2 b2) {
                Integer tPc = labelPc.get(b2.target());
                Integer tRk = labelRk.get(b2.target());
                if (tPc == null || tRk == null) return null;
                plain[pc++] = b2.opcode();
                plain[pc++] = b2.cond();
                plain[pc++] = b2.a();
                plain[pc++] = b2.b();
                plain[pc++] = tPc;
                plain[pc++] = tRk;
            } else if (node instanceof IrBrNull bn) {
                Integer tPc = labelPc.get(bn.target());
                Integer tRk = labelRk.get(bn.target());
                if (tPc == null || tRk == null) return null;
                plain[pc++] = bn.opcode();
                plain[pc++] = bn.isNonNull();
                plain[pc++] = bn.src();
                plain[pc++] = tPc;
                plain[pc++] = tRk;
            } else if (node instanceof IrBrRef br) {
                Integer tPc = labelPc.get(br.target());
                Integer tRk = labelRk.get(br.target());
                if (tPc == null || tRk == null) return null;
                plain[pc++] = br.opcode();
                plain[pc++] = br.isNe();
                plain[pc++] = br.a();
                plain[pc++] = br.b();
                plain[pc++] = tPc;
                plain[pc++] = tRk;
            } else if (node instanceof IrSwitch sw) {
                Integer dPc = labelPc.get(sw.dflt());
                Integer dRk = labelRk.get(sw.dflt());
                if (dPc == null || dRk == null) return null;
                int[] tPcs = new int[sw.labels().length];
                int[] tRks = new int[sw.labels().length];
                for (int k = 0; k < sw.labels().length; k++) {
                    Integer tp = labelPc.get(sw.labels()[k]);
                    Integer tr = labelRk.get(sw.labels()[k]);
                    if (tp == null || tr == null) return null;
                    tPcs[k] = tp;
                    tRks[k] = tr;
                }
                int globalSwitchId = switchBaseId + sw.switchId();
                var entry = new SwitchTableEntry(globalSwitchId, sw.keys(), tPcs, tRks, dPc, dRk);
                builtSwitches.add(entry);
                plain[pc++] = sw.opcode();
                plain[pc++] = sw.src();
                plain[pc++] = globalSwitchId;
            }
        }

        int[] encrypted = new int[totalWords];
        int rk = initialRk;
        int curPc = 0;
        for (var node : ir) {
            if (node instanceof IrLabel il) {
                rk = labelRk.get(il.label());
                continue;
            }
            int len = node.wordCount();
            for (int k = 0; k < len; k++) {
                int wVal = plain[curPc];
                encrypted[curPc] = wVal ^ ((curPc * isa.k1) ^ rk ^ methodToken);
                rk = isa.stepRk(rk, wVal);
                curPc++;
            }
            if (node instanceof IrRekey rkNode) {
                rk = labelRk.get(rkNode.targetLabel());
            }
        }

        pool.switches.addAll(builtSwitches);
        return new CompiledMethod(methodToken, initialRk, numRegs, encrypted, builtSwitches);
    }

    private static ArrayList<Ir> fuseSuperinstructions(ArrayList<Ir> ir, VmIsa isa) {
        var out = new ArrayList<Ir>(ir.size());
        int i = 0;
        while (i < ir.size()) {
            if (i + 1 < ir.size()
                    && ir.get(i) instanceof IrWords a
                    && ir.get(i + 1) instanceof IrWords b
                    && a.words().length == 4
                    && b.words().length == 4) {
                int[] aw = a.words();
                int[] bw = b.words();
                int fusedOp = -1;
                if (isa.isAny(aw[0], isa.opIadd) && isa.isAny(bw[0], isa.opIxor)) {
                    fusedOp = isa.opFusedIaddIxor;
                } else if (isa.isAny(aw[0], isa.opImul) && isa.isAny(bw[0], isa.opIadd)) {
                    fusedOp = isa.opFusedImulIadd;
                } else if (isa.isAny(aw[0], isa.opIxor) && isa.isAny(bw[0], isa.opIadd)) {
                    fusedOp = isa.opFusedIxorIadd;
                }
                if (fusedOp != -1) {
                    out.add(w(fusedOp, aw[1], aw[2], aw[3], bw[1], bw[2], bw[3]));
                    i += 2;
                    continue;
                }
            }
            out.add(ir.get(i));
            i++;
        }
        return out;
    }

    private static IrWords w(int... words) {
        return new IrWords(words);
    }

    private static void emitMove(List<Ir> ir, VmIsa isa, int dst, int src, boolean isRef) {
        ir.add(w(isRef ? isa.opRmov : isa.opPmov, dst, src));
    }

    private static int countMatchingUninit(SimpleFrame frame, SimpleValue target) {
        int count = 0;
        for (int i = 0; i < frame.getLocals(); i++) {
            if (target.equals(frame.getLocal(i))) count++;
        }
        for (int i = 0; i < frame.getStackSize(); i++) {
            if (target.equals(frame.getStack(i))) count++;
        }
        return count;
    }

    private static int computeMaxLocals(JMethod method, AbstractInsnNode[] insns) {
        int max = Math.max(method.maxLocals(), method.argSlots());
        for (var insn : insns) {
            if (insn instanceof VarInsnNode v) {
                int size = (v.getOpcode() == LLOAD || v.getOpcode() == LSTORE || v.getOpcode() == DLOAD || v.getOpcode() == DSTORE) ? 2 : 1;
                max = Math.max(max, v.var + size);
            } else if (insn instanceof IincInsnNode inc) {
                max = Math.max(max, inc.var + 1);
            }
        }
        return max;
    }

    private static Set<LabelNode> collectReferencedLabels(AbstractInsnNode[] insns) {
        var set = new HashSet<LabelNode>();
        for (var insn : insns) {
            if (insn instanceof JumpInsnNode jmp) {
                set.add(jmp.label);
            } else if (insn instanceof TableSwitchInsnNode ts) {
                set.add(ts.dflt);
                set.addAll(ts.labels);
            } else if (insn instanceof LookupSwitchInsnNode ls) {
                set.add(ls.dflt);
                set.addAll(ls.labels);
            }
        }
        return set;
    }
}
