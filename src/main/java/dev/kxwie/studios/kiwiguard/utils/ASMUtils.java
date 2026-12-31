package dev.kxwie.studios.kiwiguard.utils;

import dev.kxwie.studios.kiwiguard.tree.impl.JMethod;
import org.objectweb.asm.Opcodes;
import org.objectweb.asm.Type;
import org.objectweb.asm.tree.*;

import java.util.Arrays;

public class ASMUtils implements Opcodes {
    public static boolean isReturn(int opcode) {
        return opcode >= IRETURN && opcode <= RETURN;
    }

    public static boolean isReturn(AbstractInsnNode insn) {
        return isReturn(insn.getOpcode());
    }

    public static AbstractInsnNode pushInt(int n) {
        if(n >= -1 && n <= 5)
            return new InsnNode(ICONST_0 + n);

        if(n >= -128 && n <= 127)
            return new IntInsnNode(BIPUSH, n);
        if(n >= -32768 && n <= 32767)
            return new IntInsnNode(SIPUSH, n);

        return new LdcInsnNode(n);
    }

    public static AbstractInsnNode pushLong(long l) {
        if(l == 0 || l == 1)
            return new InsnNode((int) (LCONST_0 + l));

        return new LdcInsnNode(l);
    }

    public static AbstractInsnNode pushDouble(double d) {
        if(Double.doubleToRawLongBits(d) == 0L)
            return new InsnNode(DCONST_0);
        if(d == 1.0)
            return new InsnNode(DCONST_1);

        return new LdcInsnNode(d);
    }

    public static AbstractInsnNode pushFloat(float f) {
        if(Float.floatToRawIntBits(f) == 0)
            return new InsnNode(FCONST_0);
        if(f == 1.0f)
            return new InsnNode(FCONST_1);
        if(f == 2.0f)
            return new InsnNode(FCONST_2);

        return new LdcInsnNode(f);
    }

    public static int getInt(AbstractInsnNode insn) {
        var op = insn.getOpcode();
        if(isIconst(insn))
            return op - ICONST_0;

        if(op == BIPUSH || op == SIPUSH)
            return ((IntInsnNode) insn).operand;

        if(insn instanceof LdcInsnNode ldc)
            return (int)ldc.cst;

        throw new IllegalArgumentException("Not number insn: " + insn.getOpcode());
    }

    public static boolean isIntPush(AbstractInsnNode insn) {
        if(insn instanceof IntInsnNode node)
            return node.getOpcode() != NEWARRAY;

        if(isIconst(insn))
            return true;

        return insn instanceof LdcInsnNode ldc && ldc.cst instanceof Integer;
    }

    public static boolean isIconst(AbstractInsnNode insn) {
        return insn.getOpcode() >= ICONST_M1 && insn.getOpcode() <= ICONST_5;
    }

    
    public static void translateConcatenation(JMethod method) {
        var STACK_ARG_CONSTANT = '\u0001';
        var BSM_ARG_CONSTANT = '\u0002';

        for(var insn : method.insns()) {
            if(!(insn instanceof InvokeDynamicInsnNode indy))
                continue;

            if(!indy.bsm.getOwner().equals("java/lang/invoke/StringConcatFactory"))
                continue;

            var bsmName = indy.bsm.getName();
            boolean isMakeConcat = bsmName.equals("makeConcat");
            boolean isMakeConcatWithConstants = bsmName.equals("makeConcatWithConstants");
            if (!isMakeConcat && !isMakeConcatWithConstants)
                continue;

            var stackArgs = Type.getArgumentTypes(indy.desc);
            String pattern;
            Object[] bsmArgs;
            if (isMakeConcat) {
                pattern = String.valueOf(STACK_ARG_CONSTANT).repeat(stackArgs.length);
                bsmArgs = new Object[0];
            } else {
                if (indy.bsmArgs == null || indy.bsmArgs.length == 0 || !(indy.bsmArgs[0] instanceof String p))
                    continue;
                pattern = p;
                bsmArgs = Arrays.copyOfRange(indy.bsmArgs, 1, indy.bsmArgs.length);
            }

            int stackArgsCount = 0;
            int bsmArgsCount = 0;
            for (char c : pattern.toCharArray()) {
                if (c == STACK_ARG_CONSTANT)
                    stackArgsCount++;
                else if (c == BSM_ARG_CONSTANT)
                    bsmArgsCount++;
            }

            if(stackArgsCount != stackArgs.length || bsmArgsCount != bsmArgs.length)
                continue;

            var indices = new int[stackArgs.length];
            for(int i = 0; i < stackArgs.length; i++) {
                indices[i] = method.allocVar(stackArgs[i]);
            }

            for (int i = indices.length - 1; i >= 0; i--) {
                method.insns().insertBefore(indy, new VarInsnNode(stackArgs[i].getOpcode(ISTORE), indices[i]));
            }

            var list = new InsnList();
            var arr = pattern.toCharArray();

            int stackArgsIndex = 0;
            int bsmArgsIndex = 0;

            var builder = new StringBuilder();
            list.add(new TypeInsnNode(NEW, "java/lang/StringBuilder"));
            list.add(new InsnNode(DUP));
            list.add(new MethodInsnNode(INVOKESPECIAL, "java/lang/StringBuilder", "<init>", "()V", false));

            for (char c : arr) {
                if (c == STACK_ARG_CONSTANT) {
                    flushBuilder(list, builder);

                    var stackArg = stackArgs[stackArgsIndex];
                    var stackIndex = indices[stackArgsIndex];
                    stackArgsIndex++;

                    if (stackArg.getSort() == Type.OBJECT || stackArg.getSort() == Type.ARRAY) {
                        list.add(new VarInsnNode(ALOAD, stackIndex));
                        String appendDesc = stackArg.getDescriptor().equals("Ljava/lang/String;")
                                ? "(Ljava/lang/String;)Ljava/lang/StringBuilder;"
                                : "(Ljava/lang/Object;)Ljava/lang/StringBuilder;";
                        list.add(new MethodInsnNode(INVOKEVIRTUAL, "java/lang/StringBuilder", "append", appendDesc, false));
                    } else {
                        list.add(new VarInsnNode(stackArg.getOpcode(ILOAD), stackIndex));
                        var adaptedDescriptor = stackArg.getDescriptor();
                        if (adaptedDescriptor.equals("B") || adaptedDescriptor.equals("S"))
                            adaptedDescriptor = "I";

                        list.add(new MethodInsnNode(INVOKEVIRTUAL, "java/lang/StringBuilder", "append", "(" + adaptedDescriptor + ")Ljava/lang/StringBuilder;", false));
                    }
                } else if (c == BSM_ARG_CONSTANT) {
                    flushBuilder(list, builder);

                    var cst = bsmArgs[bsmArgsIndex++];
                    list.add(new LdcInsnNode(cst));
                    String appendDesc;
                    if (cst instanceof String) {
                        appendDesc = "(Ljava/lang/String;)Ljava/lang/StringBuilder;";
                    } else if (cst instanceof Integer) {
                        appendDesc = "(I)Ljava/lang/StringBuilder;";
                    } else if (cst instanceof Long) {
                        appendDesc = "(J)Ljava/lang/StringBuilder;";
                    } else if (cst instanceof Float) {
                        appendDesc = "(F)Ljava/lang/StringBuilder;";
                    } else if (cst instanceof Double) {
                        appendDesc = "(D)Ljava/lang/StringBuilder;";
                    } else if (cst instanceof org.objectweb.asm.ConstantDynamic cd) {
                        String d = cd.getDescriptor();
                        if ("B".equals(d) || "S".equals(d) || "I".equals(d)) {
                            appendDesc = "(I)Ljava/lang/StringBuilder;";
                        } else if ("J".equals(d) || "F".equals(d) || "D".equals(d) || "Z".equals(d) || "C".equals(d)) {
                            appendDesc = "(" + d + ")Ljava/lang/StringBuilder;";
                        } else if ("Ljava/lang/String;".equals(d)) {
                            appendDesc = "(Ljava/lang/String;)Ljava/lang/StringBuilder;";
                        } else {
                            appendDesc = "(Ljava/lang/Object;)Ljava/lang/StringBuilder;";
                        }
                    } else {
                        appendDesc = "(Ljava/lang/Object;)Ljava/lang/StringBuilder;";
                    }
                    list.add(new MethodInsnNode(INVOKEVIRTUAL, "java/lang/StringBuilder", "append", appendDesc, false));
                } else {
                    builder.append(c);
                }
            }

            flushBuilder(list, builder);
            list.add(new MethodInsnNode(INVOKEVIRTUAL, "java/lang/StringBuilder", "toString", "()Ljava/lang/String;", false));

            method.insns().insertBefore(indy, list);
            method.insns().remove(indy);
        }
    }

    private static void flushBuilder(InsnList list, StringBuilder builder) {
        if (!builder.isEmpty()) {
            list.add(new LdcInsnNode(builder.toString()));
            list.add(new MethodInsnNode(INVOKEVIRTUAL, "java/lang/StringBuilder", "append", "(Ljava/lang/String;)Ljava/lang/StringBuilder;", false));
            builder.setLength(0);
        }
    }

    public static AbstractInsnNode box(InsnList list, Type type) {
        MethodInsnNode m;
        switch (type.getSort()) {
            case Type.CHAR -> list.add(m = new MethodInsnNode(INVOKESTATIC, "java/lang/Character", "valueOf", "(C)Ljava/lang/Character;", false));
            case Type.INT -> list.add(m = new MethodInsnNode(INVOKESTATIC, "java/lang/Integer", "valueOf", "(I)Ljava/lang/Integer;", false));
            case Type.BYTE -> list.add(m = new MethodInsnNode(INVOKESTATIC, "java/lang/Byte", "valueOf", "(B)Ljava/lang/Byte;", false));
            case Type.SHORT -> list.add(m = new MethodInsnNode(INVOKESTATIC, "java/lang/Short", "valueOf", "(S)Ljava/lang/Short;", false));
            case Type.FLOAT -> list.add(m = new MethodInsnNode(INVOKESTATIC, "java/lang/Float", "valueOf", "(F)Ljava/lang/Float;", false));
            case Type.DOUBLE -> list.add(m = new MethodInsnNode(INVOKESTATIC, "java/lang/Double", "valueOf", "(D)Ljava/lang/Double;", false));
            case Type.LONG -> list.add(m = new MethodInsnNode(INVOKESTATIC, "java/lang/Long", "valueOf", "(J)Ljava/lang/Long;", false));
            case Type.BOOLEAN -> list.add(m = new MethodInsnNode(INVOKESTATIC, "java/lang/Boolean", "valueOf", "(Z)Ljava/lang/Boolean;", false));
            default -> m = null;
        }

        return m;
    }

    public static MethodInsnNode unbox(InsnList list, Type type) {
        MethodInsnNode m = null;

        switch (type.getSort()) {
            case Type.CHAR -> {
                list.add(new TypeInsnNode(CHECKCAST, "java/lang/Character"));
                list.add(m = new MethodInsnNode(INVOKEVIRTUAL, "java/lang/Character", "charValue", "()C"));
            }
            case Type.INT -> {
                list.add(new TypeInsnNode(CHECKCAST, "java/lang/Integer"));
                list.add(m = new MethodInsnNode(INVOKEVIRTUAL, "java/lang/Integer", "intValue", "()I"));
            }
            case Type.SHORT -> {
                list.add(new TypeInsnNode(CHECKCAST, "java/lang/Short"));
                list.add(m = new MethodInsnNode(INVOKEVIRTUAL, "java/lang/Short", "shortValue", "()S"));
            }
            case Type.BYTE -> {
                list.add(new TypeInsnNode(CHECKCAST, "java/lang/Byte"));
                list.add(m = new MethodInsnNode(INVOKEVIRTUAL, "java/lang/Byte", "byteValue", "()B"));
            }
            case Type.BOOLEAN -> {
                list.add(new TypeInsnNode(CHECKCAST, "java/lang/Boolean"));
                list.add(m = new MethodInsnNode(INVOKEVIRTUAL, "java/lang/Boolean", "booleanValue", "()Z"));
            }
            case Type.FLOAT -> {
                list.add(new TypeInsnNode(CHECKCAST, "java/lang/Float"));
                list.add(m = new MethodInsnNode(INVOKEVIRTUAL, "java/lang/Float", "floatValue", "()F"));
            }
            case Type.DOUBLE -> {
                list.add(new TypeInsnNode(CHECKCAST, "java/lang/Double"));
                list.add(m = new MethodInsnNode(INVOKEVIRTUAL, "java/lang/Double", "doubleValue", "()D"));
            }
            case Type.LONG -> {
                list.add(new TypeInsnNode(CHECKCAST, "java/lang/Long"));
                list.add(m = new MethodInsnNode(INVOKEVIRTUAL, "java/lang/Long", "longValue", "()J"));
            }
            case Type.OBJECT, Type.ARRAY -> list.add(new TypeInsnNode(CHECKCAST, type.getInternalName()));
        }

        return m;
    }

    public static int estimateBytecodeSize(InsnList insns) {
        int bytes = 0;
        for (var insn : insns) {
            int op = insn.getOpcode();
            if (op < 0) continue;
            if (insn instanceof TableSwitchInsnNode ts) {
                bytes += 16 + Math.max(0, ts.max - ts.min + 1) * 4;
            } else if (insn instanceof LookupSwitchInsnNode ls) {
                bytes += 12 + (ls.labels != null ? ls.labels.size() * 8 : 0);
            } else if (insn instanceof InvokeDynamicInsnNode || op == INVOKEINTERFACE) {
                bytes += 5;
            } else if (insn instanceof MultiANewArrayInsnNode) {
                bytes += 4;
            } else if (insn instanceof FieldInsnNode || insn instanceof MethodInsnNode
                    || insn instanceof TypeInsnNode || insn instanceof JumpInsnNode
                    || insn instanceof LdcInsnNode || op == SIPUSH || op == IINC) {
                bytes += 3;
            } else if (insn instanceof VarInsnNode v) {
                bytes += (v.var <= 3) ? 1 : (v.var <= 255 ? 2 : 4);
            } else if (insn instanceof IntInsnNode) {
                bytes += 2;
            } else {
                bytes += 1;
            }
        }
        return bytes;
    }
}
