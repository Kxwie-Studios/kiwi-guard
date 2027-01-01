package dev.kxwie.studios.kiwiguard.transform.impl.vm;

import dev.kxwie.studios.kiwiguard.context.Context;
import dev.kxwie.studios.kiwiguard.exclude.Exclusions;
import dev.kxwie.studios.kiwiguard.property.Property;
import dev.kxwie.studios.kiwiguard.transform.Setting;
import dev.kxwie.studios.kiwiguard.transform.Transformer;
import dev.kxwie.studios.kiwiguard.tree.impl.JClass;
import dev.kxwie.studios.kiwiguard.tree.impl.JMethod;
import dev.kxwie.studios.kiwiguard.utils.ASMUtils;
import dev.kxwie.studios.kiwiguard.utils.InsnBuilder;
import org.objectweb.asm.Type;
import org.objectweb.asm.tree.AnnotationNode;
import org.objectweb.asm.tree.InsnNode;
import org.objectweb.asm.tree.LabelNode;

import java.util.ArrayList;
import java.util.List;
import java.util.regex.Pattern;

public class BytecodeVirtualizerTransformer extends Transformer {
    private static final int MAX_METHOD_INSNS = 2400;

    private final Setting<String> classRegex = setting("classRegex", ".*");
    private final Setting<String> methodRegex = setting("methodRegex", ".*");
    private final Setting<Boolean> annotationsOnly = setting("annotationsOnly", false);
    private final Setting<Integer> maxMethods = setting("maxMethods", 64);
    private final Setting<Integer> minInsns = setting("minInsns", 12);

    private record VirtualizedEntry(JClass clazz, JMethod method, VmCompiler.CompiledMethod compiled, int methodId) {}

    public BytecodeVirtualizerTransformer() {
        super("Bytecode Virtualizer", "virtualize");
    }

    public boolean willTarget(JClass clazz, JMethod method) {
        if (clazz.isModule() || clazz.isAnnotation() || clazz.isInterface() || clazz.isEnum())
            return false;
        if (clazz.properties().has(Property.SYNTHETIC_HELPER, Property.IGNORE_VIRTUALIZE))
            return false;
        if (Exclusions.VIRTUALIZE.excluded(clazz) || Exclusions.VIRTUALIZE.excluded(clazz, method))
            return false;
        if (method.isAbstract() || method.isNative() || method.isSynchronized() || method.isSpecial())
            return false;
        if (method.properties().has(Property.STRING_DECRYPTOR, Property.INTEGER_DECRYPTOR, Property.IGNORE_VIRTUALIZE))
            return false;
        if (!method.traps().isEmpty())
            return false;
        int sz = method.insns().size();
        if (sz == 0 || sz > MAX_METHOD_INSNS)
            return false;

        boolean annotated = hasVirtualizeAnnotation(clazz.core().visibleAnnotations, clazz.core().invisibleAnnotations)
                || hasVirtualizeAnnotation(method.core().visibleAnnotations, method.core().invisibleAnnotations);
        if (annotated)
            return true;

        if (annotationsOnly.value())
            return false;
        if (sz < minInsns.value())
            return false;

        var cPat = classRegex.value();
        if (cPat != null && !cPat.isEmpty() && !".*".equals(cPat)) {
            if (!Pattern.matches(cPat, clazz.originalName()) && !Pattern.matches(cPat, clazz.name()))
                return false;
        }
        var mPat = methodRegex.value();
        if (mPat != null && !mPat.isEmpty() && !".*".equals(mPat)) {
            if (!Pattern.matches(mPat, method.originalName()) && !Pattern.matches(mPat, method.name()))
                return false;
        }
        return true;
    }

    private static boolean hasVirtualizeAnnotation(List<AnnotationNode> vis, List<AnnotationNode> invis) {
        return containsVirtualize(vis) || containsVirtualize(invis);
    }

    private static boolean containsVirtualize(List<AnnotationNode> list) {
        if (list == null) return false;
        for (var ann : list) {
            if (ann.desc != null && ann.desc.endsWith("/KiwiVirtualize;")) {
                return true;
            }
        }
        return false;
    }

    @Override
    public void transform(Context context) {
        var rng = rng(context);
        var isa = new VmIsa(rng);
        var pool = new VmCompiler.Pool();
        var entries = new ArrayList<VirtualizedEntry>();
        var compiledList = new ArrayList<VmCompiler.CompiledMethod>();

        int limit = Math.max(1, maxMethods.value());

        for (var clazz : context.classes()) {
            if (entries.size() >= limit)
                break;

            for (var method : clazz.methods()) {
                if (entries.size() >= limit)
                    break;
                if (!willTarget(clazz, method))
                    continue;

                var compiled = VmCompiler.compile(context, clazz, method, isa, pool, rng);
                if (compiled == null)
                    continue;

                int id = compiledList.size();
                compiledList.add(compiled);
                entries.add(new VirtualizedEntry(clazz, method, compiled, id));
            }
        }

        if (entries.isEmpty())
            return;

        var generated = VmRuntimeGenerator.generate(context, isa, pool, compiledList, rng);
        for (var entry : entries) {
            replaceWithStub(context, entry, generated);
            markChange();
        }
    }

    private static void replaceWithStub(Context context, VirtualizedEntry entry, VmRuntimeGenerator.GeneratedVm vm) {
        var method = entry.method();
        var cm = entry.compiled();
        var args = method.args();
        var retType = method.returnType();

        method.insns().clear();
        method.localVariables().clear();
        method.core().visibleLocalVariableAnnotations = null;
        method.core().invisibleLocalVariableAnnotations = null;

        int argSlots = method.argSlots();
        int pArrSlot = argSlots;
        int rArrSlot = argSlots + 1;
        method.setMaxLocals(argSlots + 2);

        var b = new InsnBuilder()
                .label(new LabelNode())
                ._int(cm.numRegs())
                .method(INVOKESTATIC, vm.vmClass().name(), vm.rentPMethod().name(), vm.rentPMethod().desc()).addProps(context, Property.IGNORE_REF_OBFUSCATION)
                ._var(ASTORE, pArrSlot)
                ._int(cm.numRegs())
                .anewarray("java/lang/Object")
                ._var(ASTORE, rArrSlot);

        int slot = 0;
        if (!method.isStatic()) {
            b._var(ALOAD, rArrSlot)
                    ._int(0)
                    ._var(ALOAD, 0)
                    .aastore();
            slot = 1;
        }
        for (var arg : args) {
            if (arg.getSort() == Type.OBJECT || arg.getSort() == Type.ARRAY) {
                b._var(ALOAD, rArrSlot)
                        ._int(slot)
                        ._var(ALOAD, slot)
                        .aastore();
            } else if (arg.getSort() == Type.LONG) {
                b._var(ALOAD, pArrSlot)
                        ._int(slot)
                        ._var(LLOAD, slot)
                        .lastore();
            } else {
                b._var(ALOAD, pArrSlot)
                        ._int(slot)
                        ._var(ILOAD, slot)
                        .i2l()
                        .lastore();
            }
            slot += arg.getSize();
        }

        long callerHash = vm.probeGen().computeCallerHashForProbe(
                entry.clazz().name().replace('/', '.'),
                method.name(),
                method.desc()
        );
        int maskedTok = cm.methodToken() ^ ((int) callerHash) ^ ((int) (callerHash >>> 32));

        b.method(INVOKESTATIC, "java/lang/invoke/MethodHandles", "lookup", "()Ljava/lang/invoke/MethodHandles$Lookup;").addProps(context, Property.IGNORE_REF_OBFUSCATION)
                ._int(entry.methodId())
                ._int(maskedTok)
                ._var(ALOAD, pArrSlot)
                ._var(ALOAD, rArrSlot)
                .method(INVOKESTATIC, vm.vmClass().name(), vm.execMethod().name(), vm.execMethod().desc()).addProps(context, Property.IGNORE_REF_OBFUSCATION);

        switch (retType.getSort()) {
            case Type.VOID -> b.pop()._return();
            case Type.BOOLEAN -> {
                var fLbl = new LabelNode();
                var dLbl = new LabelNode();
                b.type(CHECKCAST, "java/lang/Long")
                        .method(INVOKEVIRTUAL, "java/lang/Long", "longValue", "()J")
                        .l2i()
                        .jump(IFEQ, fLbl)
                        ._int(1)
                        ._goto(dLbl)
                        .label(fLbl)
                        ._int(0)
                        .label(dLbl)
                        ._ireturn();
            }
            case Type.BYTE -> b.type(CHECKCAST, "java/lang/Long")
                    .method(INVOKEVIRTUAL, "java/lang/Long", "longValue", "()J")
                    .l2i().i2b()._ireturn();
            case Type.CHAR -> b.type(CHECKCAST, "java/lang/Long")
                    .method(INVOKEVIRTUAL, "java/lang/Long", "longValue", "()J")
                    .l2i().i2c()._ireturn();
            case Type.SHORT -> b.type(CHECKCAST, "java/lang/Long")
                    .method(INVOKEVIRTUAL, "java/lang/Long", "longValue", "()J")
                    .l2i().i2s()._ireturn();
            case Type.INT -> b.type(CHECKCAST, "java/lang/Long")
                    .method(INVOKEVIRTUAL, "java/lang/Long", "longValue", "()J")
                    .l2i()._ireturn();
            case Type.LONG -> b.type(CHECKCAST, "java/lang/Long")
                    .method(INVOKEVIRTUAL, "java/lang/Long", "longValue", "()J")
                    ._lreturn();
            case Type.OBJECT, Type.ARRAY -> {
                if (!"java/lang/Object".equals(retType.getInternalName())) {
                    b.type(CHECKCAST, retType.getInternalName());
                }
                b._areturn();
            }
            default -> b.add(new InsnNode(ARETURN));
        }

        method.insns().add(b.result());
        method.properties().add(Property.IGNORE_FLOW);
    }
}
