package dev.kxwie.studios.kiwiguard.transform.impl.data.strings;

import dev.kxwie.studios.kiwiguard.context.Context;
import dev.kxwie.studios.kiwiguard.exclude.Exclusions;
import dev.kxwie.studios.kiwiguard.log.Logger;
import dev.kxwie.studios.kiwiguard.property.Property;
import dev.kxwie.studios.kiwiguard.transform.Setting;
import dev.kxwie.studios.kiwiguard.transform.Transformer;
import dev.kxwie.studios.kiwiguard.transform.impl.data.strings.decryptors.CondyStringDecryptor;
import dev.kxwie.studios.kiwiguard.transform.impl.data.strings.decryptors.DefaultStringDecryptor;
import dev.kxwie.studios.kiwiguard.transform.impl.data.strings.decryptors.PolymorphicStringDecryptor;
import dev.kxwie.studios.kiwiguard.transform.impl.data.strings.initializers.AESStringInitializer;
import dev.kxwie.studios.kiwiguard.transform.impl.data.strings.initializers.DefaultStringInitializer;
import dev.kxwie.studios.kiwiguard.transform.impl.data.strings.initializers.XorStringInitializer;
import dev.kxwie.studios.kiwiguard.tree.impl.JClass;
import dev.kxwie.studios.kiwiguard.utils.ASMUtils;
import org.objectweb.asm.tree.LdcInsnNode;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Random;
import java.util.function.Supplier;

public class StringEncryptTransformer extends Transformer {
    private final Setting<Boolean> translateConcat = setting("translateConcat", true);
    private final Setting<Integer> minLength = setting("minLength", 1);
    private final Setting<String> mode = setting("mode", "mixed");
    private final Setting<Boolean> useCondy = setting("useCondy", true);

    private static final List<Supplier<IStringInitializer>> initializers = List.of(
            DefaultStringInitializer::new,
            XorStringInitializer::new,
            AESStringInitializer::new
    );

    public StringEncryptTransformer() {
        super("Encrypt String Constants", "encryptStrings");
    }

    private IStringInitializer selectInitializer(Random rng) {
        return switch (mode.value().toLowerCase(Locale.ROOT)) {
            case "default" -> new DefaultStringInitializer();
            case "xor" -> new XorStringInitializer();
            case "aes" -> new AESStringInitializer();
            default -> initializers.get(rng.nextInt(initializers.size())).get();
        };
    }

    private IStringDecryptor selectDecryptor(JClass clazz, Random rng) {
        boolean supportsCondy = (clazz.version() & 0xFFFF) >= V11;
        String m = mode.value().toLowerCase(Locale.ROOT);
        if (supportsCondy && ("condy".equals(m) || ("mixed".equals(m) && useCondy.value() && rng.nextBoolean()))) {
            return new CondyStringDecryptor(rng);
        }
        return rng.nextBoolean() ? new DefaultStringDecryptor(rng) : new PolymorphicStringDecryptor(rng);
    }

    private static int estimatedPackedBytes(String str, boolean aes) {
        if (aes) {
            int maxUtf8 = str.length() * 2;
            int padded = ((maxUtf8 / 16) + 1) * 16;
            return ((padded + 2) / 3) * 4;
        }
        return str.length() * 3;
    }

    @Override
    public void transform(Context context) {
        var rng = rng(context);

        for (var clazz : context.classes()) {
            if (clazz.isModule())
                continue;

            if (clazz.isInterface() && clazz.version() < V1_8)
                continue;

            if (Exclusions.STRING_ENCRYPTION.excluded(clazz))
                continue;

            var strings = new ArrayList<String>();
            int packedUtf8Bytes = 0;
            int lenStrUtf8Bytes = 0;
            var fieldName = context.dictionary().newFieldName(clazz, "[Ljava/lang/String;");

            var initializer = selectInitializer(rng);
            boolean isAes = initializer instanceof AESStringInitializer;
            var decryptor = selectDecryptor(clazz, rng);
            decryptor.setName(context.dictionary().newMethodName(clazz, decryptor.getDescriptor()));

            for (var method : clazz.methods()) {
                if (Exclusions.STRING_ENCRYPTION.excluded(method))
                    continue;

                if (method.properties().has(Property.STRING_DECRYPTOR, Property.INTEGER_DECRYPTOR))
                    continue;

                if (translateConcat.value())
                    ASMUtils.translateConcatenation(method);

                var frames = method.frames(context);
                if (frames == null)
                    continue;

                for (var insn : method.insns()) {
                    if (!(insn instanceof LdcInsnNode ldc && ldc.cst instanceof String str))
                        continue;

                    if (context.properties().get(insn).has(Property.IGNORE_STRING))
                        continue;

                    if (str.length() < minLength.value())
                        continue;

                    int worstCaseBytes = estimatedPackedBytes(str, isAes);
                    if (str.length() > Character.MAX_VALUE
                            || packedUtf8Bytes + worstCaseBytes > 56000
                            || lenStrUtf8Bytes + 3 > 56000) {
                        Logger.warn("String constant in '%s' skipped to stay under CONSTANT_Utf8 size limit.", method.fullOriginalName());
                        continue;
                    }

                    method.insns().insertBefore(ldc, decryptor.addAndCall(context, method, ldc, frames, strings, str));
                    method.insns().remove(ldc);
                    packedUtf8Bytes += worstCaseBytes;
                    lenStrUtf8Bytes += 3;
                    markChange();
                }
            }

            if (strings.isEmpty()) {
                context.dictionary().revertField();
                context.dictionary().revertMethod();
                continue;
            }

            int access = (clazz.isInterface() ? ACC_PUBLIC : ACC_PRIVATE) | ACC_STATIC | ACC_FINAL;
            clazz.createField(access, fieldName, "[Ljava/lang/String;");

            String cacheName = null;
            if (decryptor.needsCacheField()) {
                cacheName = context.dictionary().newFieldName(clazz, "[Ljava/lang/Object;");
                clazz.createField(access, cacheName, "[Ljava/lang/Object;");
            }

            initializer.generate(context, clazz, fieldName, cacheName, strings);
            decryptor.generate(context, clazz, fieldName, cacheName);
        }
    }
}
