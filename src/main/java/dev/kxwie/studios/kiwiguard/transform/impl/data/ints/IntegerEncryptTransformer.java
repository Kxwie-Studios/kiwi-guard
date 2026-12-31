package dev.kxwie.studios.kiwiguard.transform.impl.data.ints;

import dev.kxwie.studios.kiwiguard.analysis.interpreter.SimpleFrame;
import dev.kxwie.studios.kiwiguard.context.Context;
import dev.kxwie.studios.kiwiguard.exclude.Exclusions;
import dev.kxwie.studios.kiwiguard.property.Property;
import dev.kxwie.studios.kiwiguard.transform.Setting;
import dev.kxwie.studios.kiwiguard.transform.Transformer;
import dev.kxwie.studios.kiwiguard.transform.impl.data.ints.decryptors.DefaultIntegerDecryptor;
import dev.kxwie.studios.kiwiguard.transform.impl.data.ints.initializers.DefaultIntegerInitializer;
import dev.kxwie.studios.kiwiguard.tree.impl.JMethod;
import dev.kxwie.studios.kiwiguard.utils.ASMUtils;
import dev.kxwie.studios.kiwiguard.utils.MathPermutations;
import org.objectweb.asm.tree.InsnList;
import org.objectweb.asm.tree.InsnNode;

import java.util.ArrayList;
import java.util.List;
import java.util.Random;
import java.util.function.Supplier;

public class IntegerEncryptTransformer extends Transformer {
    private static final int MAX_METHOD_INSNS = 2200;
    private static final int MAX_C2_BYTES = 5200;
    private static final int MAX_INLINE_PER_METHOD = 160;

    private final Setting<Boolean> encryptSmallInts = setting("encryptSmallInts", false);
    private final Setting<Boolean> inlineSynthesis = setting("inlineSynthesis", true);

    private final List<Supplier<IIntegerInitializer>> initializers = List.of(
            DefaultIntegerInitializer::new
    );

    public IntegerEncryptTransformer() {
        super("Encrypt Integer Constants", "integerEncrypt");
    }

    @Override
    public void transform(Context context) {
        var rng = rng(context);
        for (var clazz : context.classes()) {
            if (clazz.isModule())
                continue;

            if (clazz.isInterface() && clazz.version() < V1_8)
                continue;

            if (Exclusions.INTEGER_ENCRYPTION.excluded(clazz))
                continue;

            var initializer = initializers.get(rng.nextInt(initializers.size())).get();
            var decryptor = new DefaultIntegerDecryptor(context.random("int-dec:" + clazz.originalName()));

            var numbers = new ArrayList<Integer>();
            var decryptorName = context.dictionary().newMethodName(clazz, decryptor.getDescriptor());
            var fieldName = context.dictionary().newFieldName(clazz, "[I");

            decryptor.setName(decryptorName);
            for (var method : clazz.methods()) {
                if (Exclusions.INTEGER_ENCRYPTION.excluded(method))
                    continue;

                if (method.properties().has(Property.INTEGER_DECRYPTOR, Property.STRING_DECRYPTOR))
                    continue;

                if (method.insns().size() > MAX_METHOD_INSNS
                        || ASMUtils.estimateBytecodeSize(method.insns()) > MAX_C2_BYTES)
                    continue;

                var frames = method.frames(context);
                if (frames == null)
                    continue;

                int inlineCount = 0;
                for (var insn : method.insns().toArray()) {
                    if (!ASMUtils.isIntPush(insn))
                        continue;

                    boolean isSmall = ASMUtils.isIconst(insn);
                    if (isSmall && !encryptSmallInts.value())
                        continue;

                    if (context.properties().get(insn).has(Property.IGNORE_INTEGER))
                        continue;

                    if (method.insns().size() > MAX_METHOD_INSNS
                            || ASMUtils.estimateBytecodeSize(method.insns()) > MAX_C2_BYTES)
                        break;

                    var num = ASMUtils.getInt(insn);
                    var frame = frames.get(insn);
                    if (frame == null)
                        continue;

                    boolean useInline = inlineSynthesis.value()
                            && method.canSalt(frame)
                            && inlineCount < MAX_INLINE_PER_METHOD
                            && (isSmall || rng.nextBoolean());

                    if (useInline) {
                        var synth = synthesizeNonlinearInt(method, frame, num, rng);
                        method.insns().insertBefore(insn, synth);
                        method.insns().remove(insn);
                        inlineCount++;
                        markChange();
                        continue;
                    }

                    if (numbers.size() >= 4000)
                        break;

                    method.insns().insertBefore(insn, decryptor.addAndCall(context, method, insn, frames, numbers, num));
                    method.insns().remove(insn);
                    markChange();
                }
            }

            if (numbers.isEmpty()) {
                context.dictionary().revertMethod();
                context.dictionary().revertField();
                continue;
            }

            int access = (clazz.isInterface() ? ACC_PUBLIC : ACC_PRIVATE) | ACC_STATIC | ACC_FINAL;
            clazz.createField(access, fieldName, "[I");

            decryptor.generate(clazz, fieldName);
            initializer.generate(context, clazz, fieldName, numbers);
        }
    }

    private static InsnList synthesizeNonlinearInt(JMethod method, SimpleFrame frame, int value, Random rng) {
        var list = new InsnList();
        var poly = MathPermutations.QuadPoly32.random(rng);
        int encoded = poly.eval(value);
        int sh = 17 + rng.nextInt(5);
        int pre = encoded ^ (encoded >>> sh);

        if (method.canSalt(frame)) {
            int mul = rng.nextInt() | 1;
            if (mul == 1 || mul == -1) mul = 0x45D9F3B;
            int offset = pre - mul * method.salt().value();
            list.add(method.salt().load());
            list.add(ASMUtils.pushInt(mul));
            list.add(new InsnNode(IMUL));
            list.add(ASMUtils.pushInt(offset));
            list.add(new InsnNode(IADD));
        } else {
            int mask = rng.nextInt();
            list.add(ASMUtils.pushInt(mask));
            list.add(ASMUtils.pushInt(pre ^ mask));
            list.add(new InsnNode(IXOR));
        }

        list.add(new InsnNode(DUP));
        list.add(ASMUtils.pushInt(sh));
        list.add(new InsnNode(IUSHR));
        list.add(new InsnNode(IXOR));
        poly.emitInverseStackOnly(list);
        return list;
    }
}
