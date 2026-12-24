package dev.kxwie.studios.kiwiguard.transform.impl.data.ints.initializers;

import dev.kxwie.studios.kiwiguard.context.Context;
import dev.kxwie.studios.kiwiguard.property.Property;
import dev.kxwie.studios.kiwiguard.transform.impl.data.ints.IIntegerInitializer;
import dev.kxwie.studios.kiwiguard.tree.impl.JClass;
import dev.kxwie.studios.kiwiguard.utils.ASMUtils;
import dev.kxwie.studios.kiwiguard.utils.InsnBuilder;
import org.objectweb.asm.Type;
import org.objectweb.asm.tree.LabelNode;
import org.objectweb.asm.tree.LdcInsnNode;

import java.nio.charset.StandardCharsets;
import java.util.List;

public class DefaultIntegerInitializer implements IIntegerInitializer {
    @Override
    public void generate(Context context, JClass clazz, String fieldName, List<Integer> numbers) {
        var clinit = clazz.findOrCreateClinit();
        var key = context.random("int-init:" + clazz.originalName()).nextInt();
        var theStr = new StringBuilder();

        for(var num : numbers) {
            theStr.append(new String(intToBytes(num ^ key), StandardCharsets.ISO_8859_1));
        }

        
        var bytesVar = clinit.allocVar();
        var lenVar = clinit.allocVar(Type.INT_TYPE);
        var keyVar = clinit.allocVar(Type.INT_TYPE);
        var iVar = clinit.allocVar(Type.INT_TYPE);
        var iVarReal = clinit.allocVar(Type.INT_TYPE);
        var valVar = clinit.allocVar(Type.INT_TYPE);

        
        var loop = new LabelNode();

        var builder = new InsnBuilder()
                .label(new LabelNode());
        if(!clazz.hasSalt()) {
            builder.add(context.properties().add(ASMUtils.pushInt(key), Property.SENSITIVE_CONSTANT, Property.IGNORE_INTEGER));
        } else {
            builder.add(context.properties().add(ASMUtils.pushInt(key ^ clazz.salt().value()), Property.SENSITIVE_CONSTANT, Property.IGNORE_INTEGER))
                    .add(clazz.salt().load())
                    .ixor();
        }
        builder._var(ISTORE, keyVar)

                .label(new LabelNode())
                .add(context.properties().add(new LdcInsnNode(theStr.toString()), Property.IGNORE_STRING))
                .field(GETSTATIC, "java/nio/charset/StandardCharsets", "ISO_8859_1", "Ljava/nio/charset/Charset;").addProps(context, Property.IGNORE_REF_OBFUSCATION)
                .method(INVOKEVIRTUAL, "java/lang/String", "getBytes", "(Ljava/nio/charset/Charset;)[B").addProps(context, Property.IGNORE_REF_OBFUSCATION)
                ._var(ASTORE, bytesVar)

                .label(new LabelNode())
                ._var(ALOAD, bytesVar)
                .arraylength()
                ._int(4)
                .idiv()
                ._var(ISTORE, lenVar)

                .label(new LabelNode())
                ._var(ILOAD, lenVar)
                .newarray(T_INT)
                .field(PUTSTATIC, clazz.name(), fieldName, "[I")

                .label(new LabelNode())
                ._int(0)
                ._var(ISTORE, iVar)

                .label(new LabelNode())
                ._int(0)
                ._var(ISTORE, iVarReal)

                .label(loop)

                ._var(ALOAD, bytesVar)
                ._var(ILOAD, iVar)
                .baload()
                ._int(255)
                .iand()
                ._int(24)
                .ishl()

                ._var(ALOAD, bytesVar)
                ._var(ILOAD, iVar)
                ._int(1)
                .iadd()
                .baload()
                ._int(255)
                .iand()
                ._int(16)
                .ishl()
                .ior()

                ._var(ALOAD, bytesVar)
                ._var(ILOAD, iVar)
                ._int(2)
                .iadd()
                .baload()
                ._int(255)
                .iand()
                ._int(8)
                .ishl()
                .ior()

                ._var(ALOAD, bytesVar)
                ._var(ILOAD, iVar)
                ._int(3)
                .iadd()
                .baload()
                ._int(255)
                .iand()
                .ior()
                ._var(ISTORE, valVar)

                .label(new LabelNode())
                ._var(ILOAD, valVar)
                ._var(ILOAD, keyVar)
                .ixor()
                ._var(ISTORE, valVar)

                .field(GETSTATIC, clazz.name(), fieldName, "[I")
                ._var(ILOAD, iVarReal)
                ._var(ILOAD, valVar)
                .iastore()

                .label(new LabelNode())
                .iinc(iVar, 4)
                .iinc(iVarReal, 1)
                ._var(ILOAD, iVarReal)
                ._var(ILOAD, lenVar)
                .jump(IF_ICMPLT, loop);

        clinit.insertSafe(builder.result());
    }
}
