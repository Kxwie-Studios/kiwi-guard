package dev.kxwie.studios.kiwiguard.transform.impl.data.strings.decryptors;

import dev.kxwie.studios.kiwiguard.analysis.interpreter.SimpleFrame;
import dev.kxwie.studios.kiwiguard.context.Context;
import dev.kxwie.studios.kiwiguard.polymorph.IntMask;
import dev.kxwie.studios.kiwiguard.polymorph.IntPolymorphStack;
import dev.kxwie.studios.kiwiguard.polymorph.impl.AddMask;
import dev.kxwie.studios.kiwiguard.polymorph.impl.SubMask;
import dev.kxwie.studios.kiwiguard.polymorph.impl.XorMask;
import dev.kxwie.studios.kiwiguard.property.Property;
import dev.kxwie.studios.kiwiguard.transform.impl.data.strings.IStringDecryptor;
import dev.kxwie.studios.kiwiguard.tree.impl.JClass;
import dev.kxwie.studios.kiwiguard.tree.impl.JMethod;
import dev.kxwie.studios.kiwiguard.utils.ASMUtils;
import dev.kxwie.studios.kiwiguard.utils.InsnBuilder;
import org.objectweb.asm.ConstantDynamic;
import org.objectweb.asm.Handle;
import org.objectweb.asm.Type;
import org.objectweb.asm.tree.AbstractInsnNode;
import org.objectweb.asm.tree.InsnList;
import org.objectweb.asm.tree.LabelNode;
import org.objectweb.asm.tree.LdcInsnNode;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.function.Supplier;

public class CondyStringDecryptor implements IStringDecryptor {
    private static final String BSM_DESC =
            "(Ljava/lang/invoke/MethodHandles$Lookup;Ljava/lang/String;Ljava/lang/Class;II)Ljava/lang/String;";
    private static final String NAME_ALPHABET =
            "abcdefghijklmnopqrstuvwxyzABCDEFGHIJKLMNOPQRSTUVWXYZ";

    private String name;
    private final Random rng;
    private final boolean ephemeral;
    private final int idxXor, traceXor;
    private final IntPolymorphStack stack;
    private final Map<String, ConstantDynamic> perClassDedupe = new HashMap<>();

    public CondyStringDecryptor() {
        this(random, true);
    }

    public CondyStringDecryptor(Random rng) {
        this(rng, true);
    }

    public CondyStringDecryptor(Random rng, boolean ephemeral) {
        this.rng = rng;
        this.ephemeral = ephemeral;
        this.idxXor = rng.nextInt();
        this.traceXor = rng.nextInt(Short.MAX_VALUE);
        this.stack = new IntPolymorphStack();
        int masks = rng.nextInt(3, 8) + 1;

        List<Supplier<IntMask<?>>> types = List.of(
                () -> new XorMask().ofValue(rng.nextInt(Character.MAX_VALUE)),
                () -> new SubMask().ofValue(rng.nextInt(Character.MAX_VALUE)),
                () -> new AddMask().ofValue(rng.nextInt(Character.MAX_VALUE))
        );
        for (int i = 0; i < masks; i++) {
            stack.push(types.get(rng.nextInt(types.size())).get());
        }
    }

    @Override
    public void generate(Context context, JClass clazz, String fieldName, String cacheName) {
        int access = (clazz.isInterface() ? ACC_PUBLIC : ACC_PRIVATE) | ACC_STATIC;
        var method = clazz.createMethod(access, name, BSM_DESC);

        var lookupVar = method.allocVar();
        var callNameVar = method.allocVar();
        method.allocVar();
        var idxValVar = method.allocVar(Type.INT_TYPE);
        var keyValVar = method.allocVar(Type.INT_TYPE);

        var idxVar = method.allocVar(Type.INT_TYPE);
        var charArrVar = method.allocVar();
        var hashVar = method.allocVar(Type.INT_TYPE);
        var iVar = method.allocVar(Type.INT_TYPE);
        var valueVar = method.allocVar(Type.INT_TYPE);
        var resVar = method.allocVar();

        var loop = new LabelNode();
        var afterLoop = new LabelNode();
        var zeroLoop = new LabelNode();
        var afterZero = new LabelNode();

        var body = new InsnBuilder(method.insns())
                .label(new LabelNode())
                ._var(ILOAD, idxValVar)
                .add(context.properties().add(ASMUtils.pushInt(idxXor), Property.IGNORE_INTEGER))
                .ixor()
                ._var(ISTORE, idxVar)

                .field(GETSTATIC, clazz.name(), fieldName, "[Ljava/lang/String;")
                ._var(ILOAD, idxVar)
                .aaload()
                .method(INVOKEVIRTUAL, "java/lang/String", "toCharArray", "()[C")
                ._var(ASTORE, charArrVar)

                ._var(ALOAD, lookupVar)
                .method(INVOKEVIRTUAL, "java/lang/invoke/MethodHandles$Lookup", "lookupClass", "()Ljava/lang/Class;")
                .method(INVOKEVIRTUAL, "java/lang/Class", "getName", "()Ljava/lang/String;")
                .method(INVOKEVIRTUAL, "java/lang/String", "hashCode", "()I")
                ._var(ALOAD, callNameVar)
                .method(INVOKEVIRTUAL, "java/lang/String", "hashCode", "()I")
                .ixor()
                ._const(16)
                .ishr()
                ._const(traceXor)
                .ixor();

        if (clazz.hasSalt()) {
            body.add(clazz.salt().load()).ixor();
        }
        body._var(ISTORE, hashVar)

                ._int(0)
                ._var(ISTORE, iVar)

                ._var(ALOAD, charArrVar)
                .arraylength()
                .jump(IFLE, afterLoop)

                .label(loop)
                ._var(ALOAD, charArrVar)
                ._var(ILOAD, iVar)
                .dup2()
                .caload();

        body.add(stack.dumpWithList(() -> new InsnBuilder()._var(ISTORE, valueVar)._var(ILOAD, valueVar).result()));

        body._var(ILOAD, hashVar)
                .ixor()
                ._var(ILOAD, keyValVar)
                .add(context.properties().add(ASMUtils.pushInt(16), Property.IGNORE_INTEGER))
                .ishr()
                .ixor()
                .i2c()
                .castore()

                .iinc(iVar, 1)
                ._var(ILOAD, iVar)
                ._var(ALOAD, charArrVar)
                .arraylength()
                .jump(IF_ICMPLT, loop)

                .label(afterLoop)
                .type(NEW, "java/lang/String")
                .dup()
                ._var(ALOAD, charArrVar)
                .method(INVOKESPECIAL, "java/lang/String", "<init>", "([C)V");

        if (!ephemeral) {
            body.method(INVOKEVIRTUAL, "java/lang/String", "intern", "()Ljava/lang/String;");
        }

        body._var(ASTORE, resVar)
                ._int(0)
                ._var(ISTORE, iVar)
                ._var(ALOAD, charArrVar)
                .arraylength()
                .jump(IFLE, afterZero)
                .label(zeroLoop)
                ._var(ALOAD, charArrVar)
                ._var(ILOAD, iVar)
                ._int(0)
                .castore()
                .iinc(iVar, 1)
                ._var(ILOAD, iVar)
                ._var(ALOAD, charArrVar)
                .arraylength()
                .jump(IF_ICMPLT, zeroLoop)
                .label(afterZero)
                ._var(ALOAD, resVar)
                ._areturn();

        method.properties().add(Property.STRING_DECRYPTOR);
    }

    @Override
    public InsnList addAndCall(Context context, JMethod method, AbstractInsnNode callSite, Map<AbstractInsnNode, SimpleFrame> frames, List<String> strings, String str) {
        var existing = perClassDedupe.get(str);
        if (existing != null) {
            var list = new InsnList();
            list.add(context.properties().add(new LdcInsnNode(existing), Property.IGNORE_STRING));
            return list;
        }

        var owner = method.owner();
        var callerClass = owner.name().replace('/', '.');
        var callSiteName = randomName(rng);
        var traceKey = ((callerClass.hashCode() ^ callSiteName.hashCode()) >> 16) ^ traceXor;
        if (owner.hasSalt()) {
            traceKey ^= owner.salt().value();
        }
        var keyArg = rng.nextInt();
        var keyShift = keyArg >> 16;

        var chars = str.toCharArray();
        for (int i = 0; i < chars.length; i++) {
            chars[i] = (char) (chars[i] ^ traceKey ^ keyShift);
            chars[i] = (char) stack.applyInverse(chars[i]);
        }

        var idx = strings.size();
        strings.add(new String(chars));

        var bsm = new Handle(H_INVOKESTATIC, owner.name(), name, BSM_DESC, owner.isInterface());
        var condy = new ConstantDynamic(callSiteName, "Ljava/lang/String;", bsm, idx ^ idxXor, keyArg);
        perClassDedupe.put(str, condy);

        var list = new InsnList();
        list.add(context.properties().add(new LdcInsnNode(condy), Property.IGNORE_STRING));
        return list;
    }

    private static String randomName(Random rng) {
        int len = 2 + rng.nextInt(4);
        var sb = new StringBuilder(len);
        for (int i = 0; i < len; i++) {
            sb.append(NAME_ALPHABET.charAt(rng.nextInt(NAME_ALPHABET.length())));
        }
        return sb.toString();
    }

    @Override
    public void setName(String name) {
        this.name = name;
    }

    @Override
    public String getDescriptor() {
        return BSM_DESC;
    }

    @Override
    public boolean needsCacheField() {
        return false;
    }
}
