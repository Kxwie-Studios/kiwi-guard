package dev.kxwie.studios.kxwieguard.transform.impl.dynamic;

import dev.kxwie.studios.kxwieguard.classgen.impl.ReferenceObfuscationClassGenerator;
import dev.kxwie.studios.kxwieguard.context.Context;
import dev.kxwie.studios.kxwieguard.exclude.Exclusions;
import dev.kxwie.studios.kxwieguard.property.Property;
import dev.kxwie.studios.kxwieguard.transform.Transformer;
import dev.kxwie.studios.kxwieguard.utils.ASMUtils;
import dev.kxwie.studios.kxwieguard.utils.CryptUtils;
import org.objectweb.asm.Handle;
import org.objectweb.asm.Opcodes;
import org.objectweb.asm.Type;
import org.objectweb.asm.tree.*;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Set;

public class ReferenceObfuscationTransformer extends Transformer {
    private static final String SAFE_CALLSITE_ALPHABET =
            "abcdefghijklmnopqrstuvwxyzABCDEFGHIJKLMNOPQRSTUVWXYZ0123456789";
    private static final Set<String> POLYMORPHIC_OWNERS = Set.of(
            "java/lang/invoke/MethodHandle",
            "java/lang/invoke/VarHandle"
    );

    private final List<String> references = new ArrayList<>();

    public ReferenceObfuscationTransformer() {
        super("Reference Obfuscation", "referenceObfuscate");
    }

    @Override
    public void transform(Context context) {
        references.clear();
        var chars = getChars();
        var indexXor = random.nextInt();

        var gen = new ReferenceObfuscationClassGenerator(chars, indexXor);
        var refClass = gen.create(context);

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

                var frames = method.frames(context);
                if (frames == null)
                    continue;

                for(var insn : method.insns()) {
                    var frame = frames.get(insn);
                    if(frame == null)
                        continue;

                    if(!frame.isInitThis())
                        continue;

                    switch (insn) {
                        case MethodInsnNode call -> {
                            if(call.owner.startsWith("["))
                                continue;

                            if(POLYMORPHIC_OWNERS.contains(call.owner))
                                continue;

                            if(!context.referenceManager().canObfuscate(call))
                                continue;

                            if(context.properties().get(call).has(Property.IGNORE_REF_OBFUSCATION))
                                continue;

                            char callSiteChar;
                            if(call.getOpcode() == INVOKEVIRTUAL || call.getOpcode() == INVOKEINTERFACE) {
                                callSiteChar = chars[0];
                            } else if (call.getOpcode() == INVOKESTATIC) {
                                callSiteChar = chars[1];
                            } else {
                                continue;
                            }

                            var desc = call.getOpcode() == INVOKESTATIC ? call.desc : call.desc.replace("(", "(Ljava/lang/Object;");
                            var indyDesc = desc.replace(")", "II)");
                            if ((Type.getArgumentsAndReturnSizes(indyDesc) >> 2) > 255)
                                continue;

                            var decKey = random.nextInt() >> 16;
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
                                list.add(context.properties().add(ASMUtils.pushInt(masked ^ (decKey << 16)), Property.IGNORE_INTEGER));
                                list.add(new InsnNode(IXOR));
                            } else {
                                list.add(context.properties().add(ASMUtils.pushInt((decKey << 16) | random.nextInt(Short.MAX_VALUE)), Property.IGNORE_INTEGER));
                            }
                            list.add(indy);

                            method.insns().insertBefore(call, list);
                            method.insns().remove(call);
                            markChange();
                        }
                        case FieldInsnNode field -> {
                            if(!context.referenceManager().canObfuscate(field))
                                continue;

                            if(context.properties().get(field).has(Property.IGNORE_REF_OBFUSCATION))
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

                                if(owner.isLibField(fieldRef) || owner.isInterface() || owner.isRecord())
                                    continue;

                                fieldRef.removeAccessFlags(ACC_FINAL);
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

                            var decKey = method.canSalt(frames.get(insn)) ? method.salt().value() >> 16 : random.nextInt() >> 16;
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
                                list.add(context.properties().add(ASMUtils.pushInt(masked ^ (decKey << 16)), Property.IGNORE_INTEGER));
                                list.add(new InsnNode(IXOR));
                            } else {
                                list.add(context.properties().add(ASMUtils.pushInt((decKey << 16) | random.nextInt(Short.MAX_VALUE)), Property.IGNORE_INTEGER));
                            }
                            list.add(indy);

                            method.insns().insertBefore(field, list);
                            method.insns().remove(field);
                            markChange();
                        }
                        default -> {}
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
        var token = String.format("%s:%s:%s", owner, name, desc);
        token = CryptUtils.xor(token, decKey, 0);

        if(references.contains(token)) {
            return references.indexOf(token);
        } else {
            var idx = references.size();
            references.add(token);
            return idx;
        }
    }

    private char[] getChars() {
        var chars = new ArrayList<Character>(SAFE_CALLSITE_ALPHABET.length());
        for (int i = 0; i < SAFE_CALLSITE_ALPHABET.length(); i++) {
            chars.add(SAFE_CALLSITE_ALPHABET.charAt(i));
        }

        var out = new char[6];
        Collections.shuffle(chars, random);
        for(int i = 0; i < out.length; i++) {
            out[i] = chars.get(i);
        }

        return out;
    }
}
