package dev.kxwie.studios.kiwiguard.transform.impl.dynamic;

import dev.kxwie.studios.kiwiguard.classgen.impl.ReferenceObfuscationClassGenerator;
import dev.kxwie.studios.kiwiguard.context.Context;
import dev.kxwie.studios.kiwiguard.exclude.Exclusions;
import dev.kxwie.studios.kiwiguard.property.Property;
import dev.kxwie.studios.kiwiguard.transform.Setting;
import dev.kxwie.studios.kiwiguard.transform.Transformer;
import dev.kxwie.studios.kiwiguard.tree.impl.JClass;
import dev.kxwie.studios.kiwiguard.utils.ASMUtils;
import dev.kxwie.studios.kiwiguard.utils.CryptUtils;
import org.objectweb.asm.Handle;
import org.objectweb.asm.Opcodes;
import org.objectweb.asm.Type;
import org.objectweb.asm.tree.*;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Random;
import java.util.Set;

public class ReferenceObfuscationTransformer extends Transformer {
    private static final String SAFE_CALLSITE_ALPHABET =
            "abcdefghijklmnopqrstuvwxyzABCDEFGHIJKLMNOPQRSTUVWXYZ0123456789";
    private static final Set<String> POLYMORPHIC_OWNERS = Set.of(
            "java/lang/invoke/MethodHandle",
            "java/lang/invoke/VarHandle"
    );
    private static final Set<String> CALLER_SENSITIVE_OWNERS = Set.of(
            "java/lang/Class",
            "java/lang/invoke/MethodHandles",
            "java/util/ServiceLoader",
            "java/util/ResourceBundle",
            "java/sql/DriverManager",
            "java/lang/Runtime",
            "java/lang/StackWalker",
            "java/lang/reflect/Method",
            "java/lang/reflect/Field",
            "java/lang/reflect/Constructor"
    );

    private final Setting<Boolean> autoTargetInternal = setting("autoTargetInternal", false);
    private final List<String> references = new ArrayList<>();

    public ReferenceObfuscationTransformer() {
        super("Reference Obfuscation", "referenceObfuscate");
    }

    @Override
    public void transform(Context context) {
        references.clear();
        var rng = rng(context);
        var chars = getChars(rng);
        var indexXor = rng.nextInt();

        var gen = new ReferenceObfuscationClassGenerator(chars, indexXor);
        var refClass = gen.create(context);
        var virtualizer = context.findTransformer(dev.kxwie.studios.kiwiguard.transform.impl.vm.BytecodeVirtualizerTransformer.class);

        for(var clazz : context.classes()) {
            if(Exclusions.REFERENCE_OBFUSCATE.excluded(clazz))
                continue;

            if(clazz.isEnum())
                continue;

            if(clazz.version() < Opcodes.V1_7)
                continue;

            for(var method : clazz.methods()) {
                if(Exclusions.REFERENCE_OBFUSCATE.excluded(method))
                    continue;

                if(method.properties().has(Property.STRING_DECRYPTOR, Property.INTEGER_DECRYPTOR))
                    continue;

                if (virtualizer != null && virtualizer.willTarget(clazz, method))
                    continue;

                var frames = method.frames(context);
                if (frames == null)
                    continue;

                for(var insn : method.insns()) {
                    var frame = frames.get(insn);
                    if(frame == null)
                        continue;

                    if(!frame.isInitThis())
                        continue;

                    if (insn instanceof MethodInsnNode call) {
                            if(call.owner.startsWith("["))
                                continue;

                            if(POLYMORPHIC_OWNERS.contains(call.owner) || isCallerSensitive(call))
                                continue;

                            if(!canObfuscateMethod(context, call))
                                continue;

                            if(context.properties().get(call).has(Property.IGNORE_REF_OBFUSCATION))
                                continue;

                            if(isUnsafeVirtualOrPrivate(context, clazz, call))
                                continue;

                            char callSiteChar;
                            boolean isPrivateSameInstance = isPrivateSameClassInstance(context, clazz, call);
                            if (isPrivateSameInstance) {
                                callSiteChar = chars[6];
                            } else if (call.getOpcode() == INVOKEVIRTUAL || call.getOpcode() == INVOKEINTERFACE) {
                                callSiteChar = chars[0];
                            } else if (call.getOpcode() == INVOKESTATIC) {
                                callSiteChar = chars[1];
                            } else {
                                continue;
                            }

                            var desc = call.getOpcode() == INVOKESTATIC ? call.desc : call.desc.replace("(", "(Ljava/lang/Object;");
                            var indyDesc = desc.replace(")", "II)");
                            if ((Type.getArgumentsAndReturnSizes(indyDesc) >> 2) > 250 || Type.getArgumentTypes(indyDesc).length > 245)
                                continue;

                            var decKey = rng.nextInt();
                            var idx = add(call.owner, call.name, call.desc, decKey);

                            var handle = new Handle(H_INVOKESTATIC, refClass.name(), gen.outerInvoker.name(), gen.outerInvoker.desc(), false);

                            var list = new InsnList();
                            var indy = new InvokeDynamicInsnNode(
                                    Character.toString(callSiteChar),
                                    indyDesc,
                                    handle
                            );

                            int xorIndex = idx ^ indexXor;
                            list.add(context.properties().add(ASMUtils.pushInt(xorIndex), Property.IGNORE_INTEGER));
                            if(method.canSalt(frame)) {
                                var mask = method.seed();
                                var masked = method.salt().value() & mask;

                                list.add(method.salt().load());
                                list.add(context.properties().add(ASMUtils.pushInt(mask), Property.IGNORE_INTEGER));
                                list.add(new InsnNode(IAND));
                                list.add(context.properties().add(ASMUtils.pushInt(masked ^ decKey), Property.IGNORE_INTEGER));
                                list.add(new InsnNode(IXOR));
                            } else {
                                list.add(context.properties().add(ASMUtils.pushInt(decKey), Property.IGNORE_INTEGER));
                            }
                            list.add(indy);

                            method.insns().insertBefore(call, list);
                            method.insns().remove(call);
                            markChange();
                        } else if (insn instanceof FieldInsnNode field) {
                            if(!canObfuscateField(context, field))
                                continue;

                            if(context.properties().get(field).has(Property.IGNORE_REF_OBFUSCATION))
                                continue;

                            if(isPrivateCrossClassField(context, clazz, field))
                                continue;

                            var getter = field.getOpcode() == GETSTATIC || field.getOpcode() == GETFIELD;
                            var virtual = field.getOpcode() == GETFIELD || field.getOpcode() == PUTFIELD;

                            if(!getter) {
                                if (!context.hasClass(field.owner))
                                    continue;

                                var owner = context.forName(field.owner);
                                var fieldRef = owner.findFieldFull(context, field.name, field.desc);
                                if(fieldRef == null)
                                    continue;

                                if(owner.isLibField(fieldRef) || owner.isInterface() || owner.isRecord() || fieldRef.isFinal())
                                    continue;
                            }

                            char callSiteChar;
                            if(virtual) {
                                if(getter) {
                                    callSiteChar = chars[2];
                                } else callSiteChar = chars[4];
                            } else {
                                if(getter) {
                                    callSiteChar = chars[3];
                                } else callSiteChar = chars[5];
                            }

                            var bsmDesc = new StringBuilder("(");
                            if(virtual) bsmDesc.append("Ljava/lang/Object;");
                            if(getter) {
                                bsmDesc.append("II)").append(field.desc);
                            } else {
                                bsmDesc.append(field.desc).append("II)V");
                            }

                            var decKey = rng.nextInt();
                            var idx = add(field.owner, field.name, "()" + field.desc, decKey);
                            var handle = new Handle(H_INVOKESTATIC, refClass.name(), gen.outerInvoker.name(), gen.outerInvoker.desc(), false);

                            var list = new InsnList();
                            var indy = new InvokeDynamicInsnNode(
                                    Character.toString(callSiteChar),
                                    bsmDesc.toString(),
                                    handle
                            );

                            int idxXor = idx ^ indexXor;
                            list.add(context.properties().add(ASMUtils.pushInt(idxXor), Property.IGNORE_INTEGER));
                            if(method.canSalt(frame)) {
                                var mask = method.seed();
                                var masked = method.salt().value() & mask;

                                list.add(method.salt().load());
                                list.add(context.properties().add(ASMUtils.pushInt(mask), Property.IGNORE_INTEGER));
                                list.add(new InsnNode(IAND));
                                list.add(context.properties().add(ASMUtils.pushInt(masked ^ decKey), Property.IGNORE_INTEGER));
                                list.add(new InsnNode(IXOR));
                            } else {
                                list.add(context.properties().add(ASMUtils.pushInt(decKey), Property.IGNORE_INTEGER));
                            }
                            list.add(indy);

                            method.insns().insertBefore(field, list);
                            method.insns().remove(field);
                            markChange();
                        }
                }
            }
        }

        if(references.isEmpty()) {
            context.artificials().remove(refClass.name());
            return;
        }

        gen.generateClinit(context, refClass, references);
        context.saltDispatcher().setIndyField(refClass);
    }

    
    private int add(String owner, String name, String desc, int decKey) {
        owner = owner.replace('/', '.');
        var token = streamEncrypt(owner + "\u001F" + name + "\u001F" + desc, decKey);

        if(references.contains(token)) {
            return references.indexOf(token);
        } else {
            var idx = references.size();
            references.add(token);
            return idx;
        }
    }

    private static String streamEncrypt(String input, int key) {
        var chars = input.toCharArray();
        for (int i = 0; i < chars.length; i++) {
            int k = ((key * (i + 1)) ^ (key >>> 16) ^ (i * 0x45D9)) & 0xFFFF;
            chars[i] = (char) (chars[i] ^ k);
        }
        return new String(chars);
    }

    private static boolean isCallerSensitive(MethodInsnNode call) {
        if (CALLER_SENSITIVE_OWNERS.contains(call.owner))
            return true;
        return "java/lang/System".equals(call.owner)
                && ("load".equals(call.name) || "loadLibrary".equals(call.name) || "getSecurityManager".equals(call.name));
    }

    private boolean canObfuscateMethod(Context context, MethodInsnNode call) {
        if (!context.referenceManager().references().isEmpty()) {
            return context.referenceManager().canObfuscate(call);
        }
        return autoTargetInternal.value() && isInternalTarget(context, call.owner);
    }

    private boolean canObfuscateField(Context context, FieldInsnNode field) {
        if (!context.referenceManager().references().isEmpty()) {
            return context.referenceManager().canObfuscate(field);
        }
        return autoTargetInternal.value() && isInternalTarget(context, field.owner);
    }

    private static boolean isInternalTarget(Context context, String ownerName) {
        if (!context.hasJarClass(ownerName))
            return false;
        var owner = context.forName(ownerName);
        return !owner.isLibrary() && !owner.isModule() && !owner.isEnum() && !Exclusions.REFERENCE_OBFUSCATE.excluded(owner);
    }

    private static boolean isPrivateSameClassInstance(Context context, JClass caller, MethodInsnNode call) {
        if (call.getOpcode() == INVOKESTATIC || call.name.equals("<init>"))
            return false;
        if (!caller.name().equals(call.owner) || !context.hasClass(call.owner))
            return false;
        var target = caller.findMethod(call.name, call.desc).orElse(null);
        return target != null && target.isPrivate() && !target.isStatic();
    }

    private static boolean isUnsafeVirtualOrPrivate(Context context, JClass caller, MethodInsnNode call) {
        if (!context.hasClass(call.owner))
            return true;
        if (call.name.equals("<init>"))
            return true;
        var owner = context.forName(call.owner);
        var target = owner.findMethodFull(context, call.name, call.desc);
        if (target == null)
            return true;
        var declaring = target.owner().name();
        if (target.isPrivate())
            return !caller.name().equals(declaring);
        if (call.getOpcode() == INVOKESPECIAL)
            return true;
        if (target.isProtected() && !caller.name().equals(declaring))
            return true;
        if (!target.isPublic() && !target.isProtected() && !samePackage(caller.name(), declaring))
            return true;
        return false;
    }

    private static boolean isPrivateCrossClassField(Context context, JClass caller, FieldInsnNode field) {
        if (!context.hasClass(field.owner))
            return true;
        var owner = context.forName(field.owner);
        var target = owner.findFieldFull(context, field.name, field.desc);
        if (target == null)
            return true;
        var declaring = target.owner().name();
        if (target.isPrivate() && !caller.name().equals(declaring))
            return true;
        if (target.isProtected() && !caller.name().equals(declaring))
            return true;
        if (!target.isPublic() && !target.isProtected() && !samePackage(caller.name(), declaring))
            return true;
        return false;
    }

    private static boolean samePackage(String a, String b) {
        int sa = a.lastIndexOf('/');
        int sb = b.lastIndexOf('/');
        if (sa != sb)
            return false;
        return sa < 0 || a.regionMatches(0, b, 0, sa);
    }

    private char[] getChars(Random rng) {
        var chars = new ArrayList<Character>(SAFE_CALLSITE_ALPHABET.length());
        for (int i = 0; i < SAFE_CALLSITE_ALPHABET.length(); i++) {
            chars.add(SAFE_CALLSITE_ALPHABET.charAt(i));
        }

        var out = new char[7];
        Collections.shuffle(chars, rng);
        for(int i = 0; i < out.length; i++) {
            out[i] = chars.get(i);
        }

        return out;
    }
}
