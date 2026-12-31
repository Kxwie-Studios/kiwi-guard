package dev.kxwie.studios.kiwiguard.classgen.impl;

import dev.kxwie.studios.kiwiguard.classgen.IClassGen;
import dev.kxwie.studios.kiwiguard.context.Context;
import dev.kxwie.studios.kiwiguard.property.Property;
import dev.kxwie.studios.kiwiguard.tree.impl.JClass;
import dev.kxwie.studios.kiwiguard.tree.impl.JField;
import dev.kxwie.studios.kiwiguard.utils.InsnBuilder;
import org.objectweb.asm.Opcodes;
import org.objectweb.asm.tree.LabelNode;

public class TrapExceptionClassGenerator implements IClassGen, Opcodes {
    public JField tokenField;

    @Override
    public JClass create(Context context) {
        var clazz = context.createClass("java/lang/RuntimeException", ACC_PUBLIC | ACC_FINAL);
        clazz.properties().add(Property.SYNTHETIC_HELPER);
        clazz.properties().add(Property.TRAP_EXCEPTION);
        clazz.properties().add(Property.IGNORE_FLOW);
        clazz.properties().add(Property.IGNORE_VIRTUALIZE);

        tokenField = clazz.createField(ACC_PUBLIC | ACC_FINAL,
                context.dictionary().newFieldName(clazz, "I"), "I");

        var init = clazz.createMethod(ACC_PUBLIC, "<init>", "(I)V");
        new InsnBuilder(init.insns())
                .label(new LabelNode())
                ._var(ALOAD, 0)
                .method(INVOKESPECIAL, "java/lang/RuntimeException", "<init>", "()V")
                ._var(ALOAD, 0)
                ._var(ILOAD, 1)
                .field(PUTFIELD, clazz.name(), tokenField.name(), "I")
                ._return();

        var fill = clazz.createMethod(ACC_PUBLIC, "fillInStackTrace", "()Ljava/lang/Throwable;");
        new InsnBuilder(fill.insns())
                .label(new LabelNode())
                ._var(ALOAD, 0)
                ._areturn();

        context.addArtificial(clazz);
        return clazz;
    }
}
