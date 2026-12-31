package dev.kxwie.studios.kiwiguard.transform.impl.data.strings.initializers;

import dev.kxwie.studios.kiwiguard.context.Context;
import dev.kxwie.studios.kiwiguard.property.Property;
import dev.kxwie.studios.kiwiguard.transform.impl.data.strings.IStringInitializer;
import dev.kxwie.studios.kiwiguard.tree.impl.JClass;
import dev.kxwie.studios.kiwiguard.tree.impl.JMethod;
import dev.kxwie.studios.kiwiguard.utils.ASMUtils;
import dev.kxwie.studios.kiwiguard.utils.CryptUtils;
import dev.kxwie.studios.kiwiguard.utils.InsnBuilder;
import org.objectweb.asm.Type;
import org.objectweb.asm.tree.LabelNode;
import org.objectweb.asm.tree.LdcInsnNode;

import java.util.List;

public class AESStringInitializer implements IStringInitializer {
    private static final String UNMASK_DESC = "(Ljava/lang/String;Ljava/lang/String;II)[B";

    @Override
    public void generate(Context context, JClass clazz, String fieldName, String cacheName, List<String> strings) {
        var rng = context.random("aes-str:" + clazz.originalName());
        var key = (char) rng.nextInt(Character.MAX_VALUE);
        var strBuilder = new StringBuilder();
        var lengthStr = new StringBuilder();

        var aesKey = CryptUtils.getKey(rng).getEncoded();
        var aesIv = CryptUtils.getIv(rng);

        for (var str : strings) {
            var encryptedString = CryptUtils.encryptChars(str, aesKey, aesIv);
            strBuilder.append(encryptedString);
            lengthStr.append((char) (encryptedString.length() ^ key));
        }

        int keyMix = rng.nextInt();
        int ivMix = rng.nextInt();
        var keyParts = splitMasked(aesKey, key, keyMix, rng);
        var ivParts = splitMasked(aesIv, key, ivMix, rng);

        var theStr = strBuilder.toString();
        var lenStr = lengthStr.toString();

        var unmaskHelper = generateUnmaskHelper(context, clazz);
        var method = clazz.findOrCreateClinit();

        var xorKeyVar = method.allocVar(Type.INT_TYPE);
        var arrVar = method.allocVar();
        var strVar = method.allocVar();
        var lenStrVar = method.allocVar();
        var lenVar = method.allocVar(Type.INT_TYPE);
        var keyVar = method.allocVar();
        var ivVar = method.allocVar();
        var cipherVar = method.allocVar();
        var iVar = method.allocVar(Type.INT_TYPE);
        var ptrVar = method.allocVar(Type.INT_TYPE);
        var strLen = method.allocVar(Type.INT_TYPE);
        var subStrVar = method.allocVar();
        var rawBytesVar = method.allocVar();
        var decodedCharsVar = method.allocVar();
        var kVar = method.allocVar(Type.INT_TYPE);

        var body = new InsnBuilder().label(new LabelNode());
        if (clazz.hasSalt()) {
            body.add(context.properties().add(ASMUtils.pushInt(key ^ clazz.salt().value()), Property.SENSITIVE_CONSTANT, Property.IGNORE_INTEGER))
                    .add(clazz.salt().load())
                    .ixor();
        } else {
            body.add(context.properties().add(ASMUtils.pushInt(key), Property.SENSITIVE_CONSTANT, Property.IGNORE_INTEGER));
        }
        body._var(ISTORE, xorKeyVar);

        var loopLabel = new LabelNode();
        var charLoop = new LabelNode();
        var afterCharLoop = new LabelNode();
        var afterLoop = new LabelNode();

        body.label(new LabelNode())
                ._int(strings.size())
                .anewarray("java/lang/String")
                ._var(ASTORE, arrVar)

                .label(new LabelNode())
                .add(context.properties().add(new LdcInsnNode(theStr), Property.IGNORE_STRING))
                ._var(ASTORE, strVar)

                .label(new LabelNode())
                .add(context.properties().add(new LdcInsnNode(lenStr), Property.IGNORE_STRING))
                .dup()
                ._var(ASTORE, lenStrVar)
                .method(INVOKEVIRTUAL, "java/lang/String", "length", "()I").addProps(context, Property.IGNORE_REF_OBFUSCATION)
                ._var(ISTORE, lenVar)

                .add(context.properties().add(new LdcInsnNode(keyParts[0]), Property.IGNORE_STRING))
                .add(context.properties().add(new LdcInsnNode(keyParts[1]), Property.IGNORE_STRING))
                ._var(ILOAD, xorKeyVar)
                ._int(keyMix).addProps(context, Property.IGNORE_INTEGER)
                .method(INVOKESTATIC, clazz.name(), unmaskHelper.name(), unmaskHelper.desc(), clazz.isInterface()).addProps(context, Property.IGNORE_REF_OBFUSCATION)
                ._var(ASTORE, keyVar)

                .add(context.properties().add(new LdcInsnNode(ivParts[0]), Property.IGNORE_STRING))
                .add(context.properties().add(new LdcInsnNode(ivParts[1]), Property.IGNORE_STRING))
                ._var(ILOAD, xorKeyVar)
                ._int(ivMix).addProps(context, Property.IGNORE_INTEGER)
                .method(INVOKESTATIC, clazz.name(), unmaskHelper.name(), unmaskHelper.desc(), clazz.isInterface()).addProps(context, Property.IGNORE_REF_OBFUSCATION)
                ._var(ASTORE, ivVar)

                .label(new LabelNode())
                .add(context.properties().add(new LdcInsnNode("AES/CBC/PKCS5Padding"), Property.IGNORE_STRING))
                .method(INVOKESTATIC, "javax/crypto/Cipher", "getInstance", "(Ljava/lang/String;)Ljavax/crypto/Cipher;").addProps(context, Property.IGNORE_REF_OBFUSCATION)
                ._var(ASTORE, cipherVar)

                .label(new LabelNode())
                ._var(ALOAD, cipherVar)
                ._int(2)
                .type(NEW, "javax/crypto/spec/SecretKeySpec")
                .dup()
                ._var(ALOAD, keyVar)
                .add(context.properties().add(new LdcInsnNode("AES"), Property.IGNORE_STRING))
                .method(INVOKESPECIAL, "javax/crypto/spec/SecretKeySpec", "<init>", "([BLjava/lang/String;)V")
                .type(NEW, "javax/crypto/spec/IvParameterSpec")
                .dup()
                ._var(ALOAD, ivVar)
                .method(INVOKESPECIAL, "javax/crypto/spec/IvParameterSpec", "<init>", "([B)V")
                .method(INVOKEVIRTUAL, "javax/crypto/Cipher", "init", "(ILjava/security/Key;Ljava/security/spec/AlgorithmParameterSpec;)V").addProps(context, Property.IGNORE_REF_OBFUSCATION)

                .label(new LabelNode())
                ._int(0)
                .dup()
                ._var(ISTORE, iVar)
                ._var(ISTORE, ptrVar)

                ._var(ILOAD, lenVar)
                .jump(IFLE, afterLoop)

                .label(loopLabel)
                ._var(ALOAD, strVar)
                ._var(ILOAD, ptrVar)
                .dup()
                ._var(ALOAD, lenStrVar)
                ._var(ILOAD, iVar)
                .method(INVOKEVIRTUAL, "java/lang/String", "charAt", "(I)C").addProps(context, Property.IGNORE_REF_OBFUSCATION)
                ._var(ILOAD, xorKeyVar)
                .ixor()
                ._int(0xffff)
                .iand()
                .dup()
                ._var(ISTORE, strLen)
                .iadd()
                .method(INVOKEVIRTUAL, "java/lang/String", "substring", "(II)Ljava/lang/String;").addProps(context, Property.IGNORE_REF_OBFUSCATION)
                ._var(ASTORE, subStrVar)

                .label(new LabelNode())
                ._var(ALOAD, cipherVar)
                .method(INVOKESTATIC, "java/util/Base64", "getDecoder", "()Ljava/util/Base64$Decoder;").addProps(context, Property.IGNORE_REF_OBFUSCATION)
                ._var(ALOAD, subStrVar)
                .method(INVOKEVIRTUAL, "java/util/Base64$Decoder", "decode", "(Ljava/lang/String;)[B").addProps(context, Property.IGNORE_REF_OBFUSCATION)
                .method(INVOKEVIRTUAL, "javax/crypto/Cipher", "doFinal", "([B)[B").addProps(context, Property.IGNORE_REF_OBFUSCATION)
                ._var(ASTORE, rawBytesVar)

                ._var(ALOAD, rawBytesVar)
                .arraylength()
                ._int(1)
                .iushr()
                .newarray(T_CHAR)
                ._var(ASTORE, decodedCharsVar)

                ._int(0)
                ._var(ISTORE, kVar)

                ._var(ALOAD, decodedCharsVar)
                .arraylength()
                .jump(IFLE, afterCharLoop)

                .label(charLoop)
                ._var(ALOAD, decodedCharsVar)
                ._var(ILOAD, kVar)
                ._var(ALOAD, rawBytesVar)
                ._var(ILOAD, kVar)
                ._int(1)
                .ishl()
                .baload()
                ._int(255)
                .iand()
                ._int(8)
                .ishl()
                ._var(ALOAD, rawBytesVar)
                ._var(ILOAD, kVar)
                ._int(1)
                .ishl()
                ._int(1)
                .iadd()
                .baload()
                ._int(255)
                .iand()
                .ior()
                .i2c()
                .castore()
                .iinc(kVar, 1)
                ._var(ILOAD, kVar)
                ._var(ALOAD, decodedCharsVar)
                .arraylength()
                .jump(IF_ICMPLT, charLoop)

                .label(afterCharLoop)
                ._var(ALOAD, arrVar)
                ._var(ILOAD, iVar)
                .type(NEW, "java/lang/String")
                .dup()
                ._var(ALOAD, decodedCharsVar)
                .method(INVOKESPECIAL, "java/lang/String", "<init>", "([C)V")
                .aastore()

                .label(new LabelNode())
                .iinc(iVar, 1)

                .label(new LabelNode())
                ._var(ILOAD, ptrVar)
                ._var(ILOAD, strLen)
                .iadd()
                ._var(ISTORE, ptrVar)

                .label(new LabelNode())
                ._var(ILOAD, iVar)
                ._var(ILOAD, lenVar)
                .jump(IF_ICMPLT, loopLabel)

                .label(afterLoop)
                ._var(ALOAD, arrVar)
                .field(PUTSTATIC, clazz.name(), fieldName, "[Ljava/lang/String;");

        if (cacheName != null) {
            body.label(new LabelNode())
                    ._var(ILOAD, lenVar)
                    .anewarray("java/lang/Object")
                    .field(PUTSTATIC, clazz.name(), cacheName, "[Ljava/lang/Object;");
        }

        method.insertSafe(body.result());
    }

    private static JMethod generateUnmaskHelper(Context context, JClass clazz) {
        int access = (clazz.isInterface() ? ACC_PUBLIC : ACC_PRIVATE) | ACC_STATIC;
        var name = context.dictionary().newMethodName(clazz, UNMASK_DESC);
        var helper = clazz.createMethod(access, name, UNMASK_DESC);
        int aVar = helper.allocVar();
        int bVar = helper.allocVar();
        int xorKeyVar = helper.allocVar(Type.INT_TYPE);
        int mixVar = helper.allocVar(Type.INT_TYPE);
        int lenVar = helper.allocVar(Type.INT_TYPE);
        int outVar = helper.allocVar();
        int kVar = helper.allocVar(Type.INT_TYPE);

        var loop = new LabelNode();
        var done = new LabelNode();
        new InsnBuilder(helper.insns())
                .label(new LabelNode())
                ._var(ALOAD, aVar)
                .method(INVOKEVIRTUAL, "java/lang/String", "length", "()I").addProps(context, Property.IGNORE_REF_OBFUSCATION)
                .dup()
                ._var(ISTORE, lenVar)
                .newarray(T_BYTE)
                ._var(ASTORE, outVar)
                ._int(0)
                ._var(ISTORE, kVar)
                ._var(ILOAD, lenVar)
                .jump(IFLE, done)
                .label(loop)
                ._var(ALOAD, outVar)
                ._var(ILOAD, kVar)
                ._var(ALOAD, aVar)
                ._var(ILOAD, kVar)
                .method(INVOKEVIRTUAL, "java/lang/String", "charAt", "(I)C").addProps(context, Property.IGNORE_REF_OBFUSCATION)
                ._var(ALOAD, bVar)
                ._var(ILOAD, kVar)
                .method(INVOKEVIRTUAL, "java/lang/String", "charAt", "(I)C").addProps(context, Property.IGNORE_REF_OBFUSCATION)
                .ixor()
                ._var(ILOAD, xorKeyVar)
                ._var(ILOAD, kVar)
                ._int(31)
                .imul()
                ._var(ILOAD, mixVar)
                .iadd()
                .ixor()
                ._int(0xFF)
                .iand()
                .ixor()
                .i2b()
                .bastore()
                .iinc(kVar, 1)
                ._var(ILOAD, kVar)
                ._var(ILOAD, lenVar)
                .jump(IF_ICMPLT, loop)
                .label(done)
                ._var(ALOAD, outVar)
                ._areturn();

        helper.properties().add(Property.IGNORE_VIRTUALIZE);
        return helper;
    }

    private static String[] splitMasked(byte[] raw, int xorKey, int mix, java.util.Random rng) {
        var a = new char[raw.length];
        var b = new char[raw.length];
        for (int i = 0; i < raw.length; i++) {
            int m = rng.nextInt(256);
            int saltByte = (xorKey ^ (i * 31 + mix)) & 0xFF;
            a[i] = (char) m;
            b[i] = (char) ((raw[i] & 0xFF) ^ m ^ saltByte);
        }
        return new String[]{new String(a), new String(b)};
    }
}
