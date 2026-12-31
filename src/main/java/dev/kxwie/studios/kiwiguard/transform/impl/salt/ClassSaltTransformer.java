package dev.kxwie.studios.kiwiguard.transform.impl.salt;

import dev.kxwie.studios.kiwiguard.context.Context;
import dev.kxwie.studios.kiwiguard.exclude.Exclusions;
import dev.kxwie.studios.kiwiguard.property.Property;
import dev.kxwie.studios.kiwiguard.salt.impl.ClassSalt;
import dev.kxwie.studios.kiwiguard.transform.Setting;
import dev.kxwie.studios.kiwiguard.transform.Transformer;
import dev.kxwie.studios.kiwiguard.tree.impl.JClass;
import dev.kxwie.studios.kiwiguard.tree.impl.JMethod;
import dev.kxwie.studios.kiwiguard.utils.ASMUtils;
import dev.kxwie.studios.kiwiguard.utils.InsnBuilder;
import org.objectweb.asm.Type;
import org.objectweb.asm.tree.InsnList;
import org.objectweb.asm.tree.InsnNode;

public class ClassSaltTransformer extends Transformer {
    private final Setting<Boolean> unifyAccess = setting("unifyAccess", true);

    public ClassSaltTransformer() {
        super("Class Salting", "classSalting");
    }

    @Override
    public void transform(Context context) {
        var rng = rng(context);
        for(var clazz : context.classes()) {
            if(clazz.isModule())
                continue;

            if(Exclusions.CLASS_SALTING.excluded(clazz))
                continue;

            if(!clazz.isPublic()) {
                if(!unifyAccess.value())
                    continue;

                clazz.removeAccessFlags(ACC_PRIVATE);
                clazz.removeAccessFlags(ACC_PROTECTED);
                clazz.addAccessFlags(ACC_PUBLIC);
            }

            var val = rng.nextInt();
            var name = context.dictionary().newFieldName(clazz, "I");

            var field = clazz.createField(ACC_PUBLIC | ACC_STATIC | ACC_FINAL, name, "I");
            field.properties().add(Property.SALT_ARTIFACT);
            clazz.setSalt(new ClassSalt(clazz, field, val));

            for(var method : clazz.methods()) {
                if(Exclusions.CLASS_SALTING.excluded(method))
                    continue;

                if(method.hasSalt())
                    continue;

                if(method.isAbstract() || method.isNative() || method.insns().size() == 0)
                    continue;

                if(method.name().equals("<clinit>"))
                    continue;

                var saltLocal = method.allocVar(Type.INT_TYPE);
                var saltValue = rng.nextInt();
                prepSalt(context, clazz, method, saltLocal, saltValue);
                obfuscateUnprotectedSalts(context, method, saltLocal, saltValue);
            }

            markChange();
        }

        if (changes() > 0) {
            context.addArtificial(context.saltDispatcher().create(context));
        }
    }

    private void obfuscateUnprotectedSalts(Context context, JMethod method, int saltLocal, int saltValue) {
        var frames = method.frames(context);
        if (frames == null)
            return;

        for(var insn : method.insns()) {
            if(!context.properties().get(insn).has(Property.UNPROTECTED_SALT))
                continue;

            var frame = frames.get(insn);
            if(frame == null || saltLocal >= frame.getLocals() || frame.getLocal(saltLocal).isUninitialized())
                continue;

            var list = new InsnList();

            var n = ASMUtils.getInt(insn);
            var mask = method.seed();
            var masked = saltValue & mask;

            list.add(method.salt().load());
            list.add(context.properties().add(ASMUtils.pushInt(mask), Property.IGNORE_INTEGER));
            list.add(new InsnNode(IAND));
            list.add(context.properties().add(ASMUtils.pushInt(masked ^ n), Property.IGNORE_INTEGER));
            list.add(new InsnNode(IXOR));

            method.insns().insertBefore(insn, list);
            method.insns().remove(insn);
        }
    }

    private void prepSalt(Context context, JClass clazz, JMethod method, int saltLocal, int saltValue) {
        var list = new InsnBuilder();
        var mask = method.seed();
        var maskedSalt = clazz.salt().value() & mask;

        list
                .add(clazz.salt().load())
                ._int(mask).addProps(context, Property.IGNORE_INTEGER)
                .iand().addProps(context, Property.IGNORE_MBA)
                ._int(maskedSalt ^ saltValue).addProps(context, Property.IGNORE_INTEGER)
                .ixor().addProps(context, Property.IGNORE_MBA)
                ._var(ISTORE, saltLocal);

        method.makeSalt(saltValue, saltLocal);
        method.insns().insert(list.result());
    }
}
