package dev.kxwie.studios.kiwiguard.transform.impl.security;

import dev.kxwie.studios.kiwiguard.context.Context;
import dev.kxwie.studios.kiwiguard.property.Property;
import dev.kxwie.studios.kiwiguard.transform.Transformer;
import dev.kxwie.studios.kiwiguard.tree.impl.JClass;
import dev.kxwie.studios.kiwiguard.utils.InsnBuilder;
import org.objectweb.asm.Type;
import org.objectweb.asm.tree.LabelNode;
import org.objectweb.asm.tree.MethodInsnNode;

import java.util.Random;

public class AntiAgentTransformer extends Transformer {
    private static final String[] TARGET_PREFIXES = {
            "-javaagent",
            "-agentlib:",
            "-agentpath",
            "-xrunjdwp:",
            "-xdebug"
    };

    public AntiAgentTransformer() {
        super("Anti-Agent Guard", "antiAgent");
    }

    private static int polyHash(String s, int len, int init, int mul) {
        int h = init;
        for (int i = 0; i < len; i++) {
            h = (h ^ s.charAt(i)) * mul;
        }
        return h;
    }

    @Override
    public void transform(Context context) {
        var rng = rng(context);
        int init = rng.nextInt() | 1;
        int mul = (rng.nextInt() | 1);
        if (mul == 1 || mul == -1) {
            mul = 0x45D9F3B;
        }

        var guardClass = context.createClass("java/lang/Object", ACC_PUBLIC | ACC_FINAL);
        guardClass.properties().add(Property.SYNTHETIC_HELPER);
        guardClass.properties().add(Property.IGNORE_VIRTUALIZE);
        guardClass.properties().add(Property.IGNORE_ARRAY_SHIELD);

        var hashDesc = "(Ljava/lang/String;I)I";
        var hashMethod = guardClass.createMethod(
                ACC_PRIVATE | ACC_STATIC,
                context.dictionary().newMethodName(guardClass, hashDesc),
                hashDesc
        );
        int sVar = hashMethod.allocVar();
        int lenVar = hashMethod.allocVar(Type.INT_TYPE);
        int hVar = hashMethod.allocVar(Type.INT_TYPE);
        int iVar = hashMethod.allocVar(Type.INT_TYPE);
        var hLoop = new LabelNode();
        var hDone = new LabelNode();
        new InsnBuilder(hashMethod.insns())
                .label(new LabelNode())
                ._int(init)._var(ISTORE, hVar)
                ._int(0)._var(ISTORE, iVar)
                .label(hLoop)
                ._var(ILOAD, iVar)._var(ILOAD, lenVar).jump(IF_ICMPGE, hDone)
                ._var(ILOAD, hVar)
                ._var(ALOAD, sVar)._var(ILOAD, iVar)
                .method(INVOKEVIRTUAL, "java/lang/String", "charAt", "(I)C")
                .ixor()
                ._int(mul).imul()
                ._var(ISTORE, hVar)
                .iinc(iVar, 1)
                ._goto(hLoop)
                .label(hDone)
                ._var(ILOAD, hVar)._ireturn();

        var checkDesc = "()V";
        var checkMethod = guardClass.createMethod(
                ACC_PUBLIC | ACC_STATIC,
                context.dictionary().newMethodName(guardClass, checkDesc),
                checkDesc
        );
        var flagField = guardClass.createField(
                ACC_PRIVATE | ACC_STATIC,
                context.dictionary().newFieldName(guardClass, "Z"),
                "Z"
        );

        int listVar = checkMethod.allocVar();
        int itVar = checkMethod.allocVar();
        int argVar = checkMethod.allocVar();
        int argLenVar = checkMethod.allocVar(Type.INT_TYPE);
        int h10Var = checkMethod.allocVar(Type.INT_TYPE);
        int h7Var = checkMethod.allocVar(Type.INT_TYPE);

        var startTry = new LabelNode();
        var endTry = new LabelNode();
        var catchHandler = new LabelNode();
        var doneLbl = new LabelNode();
        var loopLbl = new LabelNode();
        var nextArgLbl = new LabelNode();
        var checkLen7Lbl = new LabelNode();
        var tripLbl = new LabelNode();

        int t0 = polyHash(TARGET_PREFIXES[0], 10, init, mul);
        int t1 = polyHash(TARGET_PREFIXES[1], 10, init, mul);
        int t2 = polyHash(TARGET_PREFIXES[2], 10, init, mul);
        int t3 = polyHash(TARGET_PREFIXES[3], 10, init, mul);
        int t4 = polyHash(TARGET_PREFIXES[4], 7, init, mul);

        var b = new InsnBuilder(checkMethod.insns())
                .label(new LabelNode())
                .field(GETSTATIC, guardClass.name(), flagField.name(), "Z")
                .jump(IFNE, doneLbl)
                ._int(1)
                .field(PUTSTATIC, guardClass.name(), flagField.name(), "Z")
                .label(startTry)
                .method(INVOKESTATIC, "java/lang/management/ManagementFactory", "getRuntimeMXBean", "()Ljava/lang/management/RuntimeMXBean;")
                .method(INVOKEINTERFACE, "java/lang/management/RuntimeMXBean", "getInputArguments", "()Ljava/util/List;")
                ._var(ASTORE, listVar)
                ._var(ALOAD, listVar).jump(IFNULL, endTry)
                ._var(ALOAD, listVar)
                .method(INVOKEINTERFACE, "java/util/List", "iterator", "()Ljava/util/Iterator;")
                ._var(ASTORE, itVar)
                .label(loopLbl)
                ._var(ALOAD, itVar)
                .method(INVOKEINTERFACE, "java/util/Iterator", "hasNext", "()Z")
                .jump(IFEQ, endTry)
                ._var(ALOAD, itVar)
                .method(INVOKEINTERFACE, "java/util/Iterator", "next", "()Ljava/lang/Object;")
                .type(CHECKCAST, "java/lang/String")
                .field(GETSTATIC, "java/util/Locale", "ROOT", "Ljava/util/Locale;")
                .method(INVOKEVIRTUAL, "java/lang/String", "toLowerCase", "(Ljava/util/Locale;)Ljava/lang/String;")
                ._var(ASTORE, argVar)
                ._var(ALOAD, argVar)
                .method(INVOKEVIRTUAL, "java/lang/String", "length", "()I")
                ._var(ISTORE, argLenVar)
                ._var(ILOAD, argLenVar)._int(10).jump(IF_ICMPLT, checkLen7Lbl)
                ._var(ALOAD, argVar)._int(10)
                .method(INVOKESTATIC, guardClass.name(), hashMethod.name(), hashDesc)
                ._var(ISTORE, h10Var)
                ._var(ILOAD, h10Var)._int(t0).jump(IF_ICMPEQ, tripLbl)
                ._var(ILOAD, h10Var)._int(t1).jump(IF_ICMPEQ, tripLbl)
                ._var(ILOAD, h10Var)._int(t2).jump(IF_ICMPEQ, tripLbl)
                ._var(ILOAD, h10Var)._int(t3).jump(IF_ICMPEQ, tripLbl)
                .label(checkLen7Lbl)
                ._var(ILOAD, argLenVar)._int(7).jump(IF_ICMPNE, nextArgLbl)
                ._var(ALOAD, argVar)._int(7)
                .method(INVOKESTATIC, guardClass.name(), hashMethod.name(), hashDesc)
                ._var(ISTORE, h7Var)
                ._var(ILOAD, h7Var)._int(t4).jump(IF_ICMPEQ, tripLbl)
                .label(nextArgLbl)
                ._goto(loopLbl)
                .label(endTry)
                ._goto(doneLbl)
                .label(catchHandler)
                .pop()
                ._goto(doneLbl)
                .label(tripLbl)
                .type(NEW, "java/lang/VerifyError")
                .dup()
                .method(INVOKESPECIAL, "java/lang/VerifyError", "<init>", "()V")
                .athrow()
                .label(doneLbl)
                ._return();

        checkMethod.traps().add(new org.objectweb.asm.tree.TryCatchBlockNode(
                startTry, endTry, catchHandler, "java/lang/LinkageError"
        ));
        checkMethod.traps().add(new org.objectweb.asm.tree.TryCatchBlockNode(
                startTry, endTry, catchHandler, "java/lang/SecurityException"
        ));

        hashMethod.properties().add(Property.IGNORE_FLOW);
        hashMethod.properties().add(Property.IGNORE_MBA);
        checkMethod.properties().add(Property.IGNORE_FLOW);
        checkMethod.properties().add(Property.IGNORE_MBA);

        boolean injected = false;
        for (JClass clazz : context.classes()) {
            if (clazz.isModule() || clazz.isInterface() || clazz.isAnnotation()) {
                continue;
            }
            if (clazz.properties().has(Property.SYNTHETIC_HELPER)) {
                continue;
            }
            var clinit = clazz.findOrCreateClinit();
            clinit.insns().insert(new MethodInsnNode(
                    INVOKESTATIC, guardClass.name(), checkMethod.name(), checkDesc, false
            ));
            for (var mn : clazz.methods()) {
                if ("main".equals(mn.originalName()) && "([Ljava/lang/String;)V".equals(mn.desc()) && !mn.isAbstract() && !mn.isNative()) {
                    mn.insns().insert(new MethodInsnNode(
                            INVOKESTATIC, guardClass.name(), checkMethod.name(), checkDesc, false
                    ));
                }
            }
            injected = true;
        }

        if (injected) {
            context.addArtificial(guardClass);
            markChange();
        }
    }
}
