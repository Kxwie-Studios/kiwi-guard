package dev.kxwie.studios.kiwiguard.transform.impl.data.strings;

import dev.kxwie.studios.kiwiguard.classgen.impl.StackFrameProbeClassGenerator;
import dev.kxwie.studios.kiwiguard.context.Context;
import dev.kxwie.studios.kiwiguard.exclude.Exclusions;
import dev.kxwie.studios.kiwiguard.log.Logger;
import dev.kxwie.studios.kiwiguard.property.Property;
import dev.kxwie.studios.kiwiguard.transform.Setting;
import dev.kxwie.studios.kiwiguard.transform.Transformer;
import dev.kxwie.studios.kiwiguard.transform.impl.data.strings.decryptors.CondyStringDecryptor;
import dev.kxwie.studios.kiwiguard.transform.impl.data.strings.decryptors.DefaultStringDecryptor;
import dev.kxwie.studios.kiwiguard.transform.impl.data.strings.decryptors.InlineEphemeralStringDecryptor;
import dev.kxwie.studios.kiwiguard.transform.impl.data.strings.decryptors.PolymorphicStringDecryptor;
import dev.kxwie.studios.kiwiguard.transform.impl.data.strings.initializers.AESStringInitializer;
import dev.kxwie.studios.kiwiguard.transform.impl.data.strings.initializers.DefaultStringInitializer;
import dev.kxwie.studios.kiwiguard.transform.impl.data.strings.initializers.XorStringInitializer;
import dev.kxwie.studios.kiwiguard.transform.impl.vm.BytecodeVirtualizerTransformer;
import dev.kxwie.studios.kiwiguard.tree.impl.JClass;
import dev.kxwie.studios.kiwiguard.tree.impl.JField;
import dev.kxwie.studios.kiwiguard.tree.impl.JMethod;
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
    private final Setting<Boolean> ephemeralStrings = setting("ephemeralStrings", true);

    private static final List<Supplier<IStringInitializer>> initializers = List.of(
            DefaultStringInitializer::new,
            XorStringInitializer::new,
            AESStringInitializer::new
    );

    private JClass probeClass;
    private JField probeInstanceField;
    private StackFrameProbeClassGenerator probeGen;

    public StringEncryptTransformer() {
        super("Encrypt String Constants", "encryptStrings");
    }

    private void ensureProbe(Context context, Random rng) {
        if (probeClass == null) {
            probeGen = new StackFrameProbeClassGenerator(rng);
            probeClass = probeGen.create(context);
            probeInstanceField = probeGen.instanceField;
        }
    }

    private IStringInitializer selectInitializer(Random rng) {
        return switch (mode.value().toLowerCase(Locale.ROOT)) {
            case "default" -> new DefaultStringInitializer();
            case "xor" -> new XorStringInitializer();
            case "aes" -> new AESStringInitializer();
            default -> initializers.get(rng.nextInt(initializers.size())).get();
        };
    }

    private IStringDecryptor selectDecryptor(Context context, JClass clazz, Random rng) {
        boolean supportsCondy = (clazz.version() & 0xFFFF) >= V11;
        boolean eph = ephemeralStrings.value();
        String m = mode.value().toLowerCase(Locale.ROOT);
        if ("ephemeral".equals(m) || "stackwalker".equals(m)) {
            ensureProbe(context, rng);
            return new InlineEphemeralStringDecryptor(rng, probeClass, probeInstanceField, probeGen, true);
        }
        if ("condy".equals(m) && supportsCondy) {
            return new CondyStringDecryptor(rng, eph);
        }
        if ("mixed".equals(m)) {
            int roll = rng.nextInt(10);
            if (roll < 6) {
                ensureProbe(context, rng);
                return new InlineEphemeralStringDecryptor(rng, probeClass, probeInstanceField, probeGen, true);
            }
            if (supportsCondy && useCondy.value() && roll < 8) {
                return new CondyStringDecryptor(rng, eph);
            }
        }
        if ((clazz.version() & 0xFFFF) >= V9) {
            ensureProbe(context, rng);
            return rng.nextBoolean()
                    ? new DefaultStringDecryptor(rng, eph, probeClass, probeInstanceField, probeGen)
                    : new PolymorphicStringDecryptor(rng, eph, probeClass, probeInstanceField, probeGen);
        }
        return rng.nextBoolean() ? new DefaultStringDecryptor(rng, eph) : new PolymorphicStringDecryptor(rng, eph);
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
        probeClass = null;
        probeInstanceField = null;
        probeGen = null;
        var rng = rng(context);
        var virtualizer = context.findTransformer(BytecodeVirtualizerTransformer.class);

        for (var clazz : context.classes()) {
            if (clazz.isModule())
                continue;

            if (clazz.isInterface() && clazz.version() < V1_8)
                continue;

            if (Exclusions.STRING_ENCRYPTION.excluded(clazz))
                continue;

            var strings = new ArrayList<String>();
            var vmStrings = new ArrayList<String>();
            int packedUtf8Bytes = 0;
            int lenStrUtf8Bytes = 0;

            var decryptor = selectDecryptor(context, clazz, rng);
            boolean inlineOnly = !decryptor.needsBackingField();
            var initializer = inlineOnly ? null : selectInitializer(rng);
            boolean isAes = initializer instanceof AESStringInitializer;

            String fieldName = inlineOnly ? null : context.dictionary().newFieldName(clazz, "[Ljava/lang/String;");
            String primaryDecName = context.dictionary().newMethodName(clazz, decryptor.getDescriptor());
            decryptor.setName(primaryDecName);

            InlineEphemeralStringDecryptor vmFallbackDecryptor = null;

            for (var method : new ArrayList<>(clazz.methods())) {
                if (Exclusions.STRING_ENCRYPTION.excluded(method))
                    continue;

                if (method.properties().has(Property.STRING_DECRYPTOR, Property.INTEGER_DECRYPTOR))
                    continue;

                if (translateConcat.value())
                    ASMUtils.translateConcatenation(method);

                var frames = method.frames(context);
                if (frames == null)
                    continue;

                boolean willVirt = virtualizer != null && virtualizer.willTarget(clazz, method);

                for (var insn : method.insns().toArray()) {
                    if (!(insn instanceof LdcInsnNode ldc && ldc.cst instanceof String str))
                        continue;

                    if (context.properties().get(insn).has(Property.IGNORE_STRING))
                        continue;

                    if (str.length() < minLength.value())
                        continue;

                    if (willVirt) {
                        if (str.length() > 18000)
                            continue;
                        if (vmFallbackDecryptor == null) {
                            vmFallbackDecryptor = new InlineEphemeralStringDecryptor(rng, null, null, false);
                            String vmDecName = context.dictionary().newMethodName(clazz, vmFallbackDecryptor.getDescriptor());
                            int suffix = 0;
                            while (vmDecName.equals(primaryDecName) || clazz.findMethod(vmDecName, vmFallbackDecryptor.getDescriptor()).isPresent()) {
                                vmDecName = context.dictionary().newMethodName("v" + (suffix == 0 ? "" : suffix), clazz, vmFallbackDecryptor.getDescriptor());
                                suffix++;
                            }
                            vmFallbackDecryptor.setName(vmDecName);
                        }
                        method.insns().insertBefore(ldc, vmFallbackDecryptor.addAndCall(context, method, ldc, frames, vmStrings, str));
                        method.insns().remove(ldc);
                        markChange();
                        continue;
                    }

                    if (inlineOnly) {
                        if (str.length() > 18000) {
                            Logger.warn("String constant in '%s' skipped to stay under CONSTANT_Utf8 size limit.", method.fullOriginalName());
                            continue;
                        }
                        method.insns().insertBefore(ldc, decryptor.addAndCall(context, method, ldc, frames, strings, str));
                        method.insns().remove(ldc);
                        markChange();
                        continue;
                    }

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

            if (vmFallbackDecryptor != null && !vmStrings.isEmpty()) {
                vmFallbackDecryptor.generate(context, clazz, null, null);
            }

            if (strings.isEmpty()) {
                if (!inlineOnly) {
                    context.dictionary().revertField();
                }
                context.dictionary().revertMethod();
                continue;
            }

            int access = (clazz.isInterface() ? ACC_PUBLIC : ACC_PRIVATE) | ACC_STATIC | ACC_FINAL;
            if (!inlineOnly) {
                clazz.createField(access, fieldName, "[Ljava/lang/String;");
            }

            String cacheName = null;
            if (decryptor.needsCacheField()) {
                cacheName = context.dictionary().newFieldName(clazz, "[Ljava/lang/Object;");
                clazz.createField(access, cacheName, "[Ljava/lang/Object;");
            }

            if (initializer != null) {
                initializer.generate(context, clazz, fieldName, cacheName, strings);
            }
            decryptor.generate(context, clazz, fieldName, cacheName);
        }
    }
}
