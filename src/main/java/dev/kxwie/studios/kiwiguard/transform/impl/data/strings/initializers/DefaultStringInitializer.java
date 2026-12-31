package dev.kxwie.studios.kiwiguard.transform.impl.data.strings.initializers;

import dev.kxwie.studios.kiwiguard.context.Context;
import dev.kxwie.studios.kiwiguard.property.Property;
import dev.kxwie.studios.kiwiguard.transform.impl.data.strings.IStringInitializer;
import dev.kxwie.studios.kiwiguard.tree.impl.JClass;
import dev.kxwie.studios.kiwiguard.utils.ASMUtils;
import dev.kxwie.studios.kiwiguard.utils.InsnBuilder;
import org.objectweb.asm.Type;
import org.objectweb.asm.tree.LabelNode;
import org.objectweb.asm.tree.LdcInsnNode;

import java.util.List;

public class DefaultStringInitializer implements IStringInitializer {
    @Override
    public void generate(Context context, JClass clazz, String fieldName, String cacheName, List<String> strings) {
        var rng = context.random("def-str:" + clazz.originalName());
        int key = rng.nextInt(Short.MAX_VALUE);
        int streamSeed = rng.nextInt();
        var strBuilder = new StringBuilder();
        var lengthStr = new StringBuilder();

        int globalPos = 0;
        for (var str : strings) {
            for (int k = 0; k < str.length(); k++) {
                int mask = ((streamSeed * (globalPos + 1)) ^ (globalPos * 0x9E37) ^ (key >>> 3)) & 0xFFFF;
                strBuilder.append((char) (str.charAt(k) ^ mask));
                globalPos++;
            }
            lengthStr.append((char) (str.length() ^ key));
        }

        var theStr = strBuilder.toString();
        var lenStr = lengthStr.toString();

        var method = clazz.findOrCreateClinit();

        var keyVar = method.allocVar(Type.INT_TYPE);
        var seedVar = method.allocVar(Type.INT_TYPE);
        var strVar = method.allocVar();
        var lenArrVar = method.allocVar();
        var strArrVar = method.allocVar();
        var iVar = method.allocVar(Type.INT_TYPE);
        var offsetVar = method.allocVar(Type.INT_TYPE);
        var lenVar = method.allocVar(Type.INT_TYPE);
        var statusVar = method.allocVar(Type.INT_TYPE);
        var bufVar = method.allocVar();
        var jVar = method.allocVar(Type.INT_TYPE);
        var posVar = method.allocVar(Type.INT_TYPE);

        var loop = new LabelNode();
        var innerLoop = new LabelNode();
        var afterInner = new LabelNode();
        var varLbl = new LabelNode();

        var builder = new InsnBuilder()
                .label(new LabelNode());
        if (clazz.hasSalt()) {
            builder.add(context.properties().add(ASMUtils.pushInt(key ^ clazz.salt().value()), Property.SENSITIVE_CONSTANT, Property.IGNORE_INTEGER))
                    .add(clazz.salt().load())
                    .ixor();
        } else {
            builder.add(context.properties().add(ASMUtils.pushInt(key), Property.SENSITIVE_CONSTANT, Property.IGNORE_INTEGER));
        }

        builder._var(ISTORE, keyVar);
        if (clazz.hasSalt()) {
            builder.add(context.properties().add(ASMUtils.pushInt(streamSeed ^ clazz.salt().value()), Property.SENSITIVE_CONSTANT, Property.IGNORE_INTEGER))
                    .add(clazz.salt().load())
                    .ixor();
        } else {
            builder.add(context.properties().add(ASMUtils.pushInt(streamSeed), Property.SENSITIVE_CONSTANT, Property.IGNORE_INTEGER));
        }
        builder._var(ISTORE, seedVar)

                .label(new LabelNode())
                .add(context.properties().add(new LdcInsnNode(theStr), Property.IGNORE_STRING))
                ._var(ASTORE, strVar)

                .label(new LabelNode())
                .add(context.properties().add(new LdcInsnNode(lenStr), Property.IGNORE_STRING))
                .method(INVOKEVIRTUAL, "java/lang/String", "toCharArray", "()[C").addProps(context, Property.IGNORE_REF_OBFUSCATION)
                ._var(ASTORE, lenArrVar)

                .label(new LabelNode())
                ._var(ALOAD, lenArrVar)
                .arraylength()
                .anewarray("java/lang/String")
                ._var(ASTORE, strArrVar)

                .label(new LabelNode())
                ._int(-1)
                ._var(ISTORE, statusVar)
                ._goto(varLbl)

                .label(loop)
                ._var(ALOAD, lenArrVar)
                ._var(ILOAD, iVar)
                .caload()
                ._var(ILOAD, keyVar)
                .ixor()
                ._var(ISTORE, lenVar)

                .label(new LabelNode())
                ._var(ILOAD, lenVar)
                .newarray(T_CHAR)
                ._var(ASTORE, bufVar)
                ._int(0)
                ._var(ISTORE, jVar)
                ._var(ILOAD, lenVar)
                .jump(IFLE, afterInner)

                .label(innerLoop)
                ._var(ILOAD, offsetVar)
                ._var(ILOAD, jVar)
                .iadd()
                ._var(ISTORE, posVar)
                ._var(ALOAD, bufVar)
                ._var(ILOAD, jVar)
                ._var(ALOAD, strVar)
                ._var(ILOAD, posVar)
                .method(INVOKEVIRTUAL, "java/lang/String", "charAt", "(I)C").addProps(context, Property.IGNORE_REF_OBFUSCATION)
                ._var(ILOAD, seedVar)
                ._var(ILOAD, posVar)
                ._int(1)
                .iadd()
                .imul()
                ._var(ILOAD, posVar)
                ._int(0x9E37)
                .imul()
                .ixor()
                ._var(ILOAD, keyVar)
                ._int(3)
                .iushr()
                .ixor()
                .ixor()
                .i2c()
                .castore()
                .iinc(jVar, 1)
                ._var(ILOAD, jVar)
                ._var(ILOAD, lenVar)
                .jump(IF_ICMPLT, innerLoop)

                .label(afterInner)
                ._var(ALOAD, strArrVar)
                ._var(ILOAD, iVar)
                .type(NEW, "java/lang/String")
                .dup()
                ._var(ALOAD, bufVar)
                .method(INVOKESPECIAL, "java/lang/String", "<init>", "([C)V")
                .aastore()

                .label(new LabelNode())
                ._var(ILOAD, offsetVar)
                ._var(ILOAD, lenVar)
                .iadd()
                ._var(ISTORE, offsetVar)

                .label(new LabelNode())
                .iinc(iVar, 1)

                .label(new LabelNode())
                ._var(ILOAD, iVar)
                ._var(ALOAD, lenArrVar)
                .arraylength()
                .jump(IF_ICMPLT, loop)

                .label(new LabelNode())
                ._int(0)
                ._var(ISTORE, statusVar)

                .label(varLbl)
                ._int(0)
                ._var(ISTORE, iVar)

                .label(new LabelNode())
                ._int(0)
                ._var(ISTORE, offsetVar)

                .label(new LabelNode())
                ._int(0)
                ._var(ISTORE, lenVar)

                .label(new LabelNode())
                ._var(ILOAD, statusVar)
                .jump(IFNE, loop)

                .label(new LabelNode())
                ._var(ALOAD, strArrVar)
                .field(PUTSTATIC, clazz.name(), fieldName, "[Ljava/lang/String;");

        if (cacheName != null) {
            builder.label(new LabelNode())
                    ._var(ALOAD, strArrVar)
                    .arraylength()
                    .anewarray("java/lang/Object")
                    .field(PUTSTATIC, clazz.name(), cacheName, "[Ljava/lang/Object;");
        }

        method.insertSafe(builder.result());
    }
}
