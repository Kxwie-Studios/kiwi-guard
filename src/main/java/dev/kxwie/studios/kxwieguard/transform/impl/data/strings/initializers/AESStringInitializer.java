package dev.kxwie.studios.kxwieguard.transform.impl.data.strings.initializers;

import dev.kxwie.studios.kxwieguard.context.Context;
import dev.kxwie.studios.kxwieguard.property.Property;
import dev.kxwie.studios.kxwieguard.transform.impl.data.strings.IStringInitializer;
import dev.kxwie.studios.kxwieguard.tree.impl.JClass;
import dev.kxwie.studios.kxwieguard.utils.ASMUtils;
import dev.kxwie.studios.kxwieguard.utils.CryptUtils;
import dev.kxwie.studios.kxwieguard.utils.InsnBuilder;
import org.objectweb.asm.Type;
import org.objectweb.asm.tree.LabelNode;
import org.objectweb.asm.tree.LdcInsnNode;

import java.nio.charset.StandardCharsets;
import java.util.List;

public class AESStringInitializer implements IStringInitializer {
    @Override
    public void generate(Context context, JClass clazz, String fieldName, String cacheName, List<String> strings) {
        var key = (char) random.nextInt(Character.MAX_VALUE);
        var strBuilder = new StringBuilder();
        var lengthStr = new StringBuilder();

        var aesKey = CryptUtils.getKey().getEncoded();
        var aesIv = CryptUtils.getIv();

        for (var str : strings) {
            var encryptedString = CryptUtils.encryptChars(str, aesKey, aesIv);
            strBuilder.append(encryptedString);
            lengthStr.append((char) (encryptedString.length() ^ key));
        }

        var keyStr = new String(aesKey, StandardCharsets.ISO_8859_1);
        var ivStr = new String(aesIv, StandardCharsets.ISO_8859_1);
        var theStr = strBuilder.toString();
        var lenStr = lengthStr.toString();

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

                .label(new LabelNode())
                .add(context.properties().add(new LdcInsnNode(keyStr), Property.IGNORE_STRING))
                .field(GETSTATIC, "java/nio/charset/StandardCharsets", "ISO_8859_1", "Ljava/nio/charset/Charset;").addProps(context, Property.IGNORE_REF_OBFUSCATION)
                .method(INVOKEVIRTUAL, "java/lang/String", "getBytes", "(Ljava/nio/charset/Charset;)[B").addProps(context, Property.IGNORE_REF_OBFUSCATION)
                ._var(ASTORE, keyVar)

                .label(new LabelNode())
                .add(context.properties().add(new LdcInsnNode(ivStr), Property.IGNORE_STRING))
                .field(GETSTATIC, "java/nio/charset/StandardCharsets", "ISO_8859_1", "Ljava/nio/charset/Charset;").addProps(context, Property.IGNORE_REF_OBFUSCATION)
                .method(INVOKEVIRTUAL, "java/lang/String", "getBytes", "(Ljava/nio/charset/Charset;)[B").addProps(context, Property.IGNORE_REF_OBFUSCATION)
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
                .field(PUTSTATIC, clazz.name(), fieldName, "[Ljava/lang/String;")

                .label(new LabelNode())
                ._var(ILOAD, lenVar)
                .anewarray("java/lang/Object")
                .field(PUTSTATIC, clazz.name(), cacheName, "[Ljava/lang/Object;");

        method.insertSafe(body.result());
    }
}
