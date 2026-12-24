package dev.kxwie.studios.kiwiguard.analysis.ref;

import dev.kxwie.studios.kiwiguard.tree.impl.JClass;
import dev.kxwie.studios.kiwiguard.tree.impl.JMethod;
import org.objectweb.asm.ConstantDynamic;
import org.objectweb.asm.Handle;
import org.objectweb.asm.tree.AbstractInsnNode;
import org.objectweb.asm.tree.InvokeDynamicInsnNode;
import org.objectweb.asm.tree.LdcInsnNode;

public record MethodCallNode(JClass callerClass, JMethod caller, JMethod method, AbstractInsnNode insn) {
    public boolean isDynamic() {
        var isCondyOrHandle = insn instanceof LdcInsnNode ldc
                && (ldc.cst instanceof ConstantDynamic || ldc.cst instanceof Handle);
        var isIndy = insn instanceof InvokeDynamicInsnNode;
        return isIndy || isCondyOrHandle;
    }

    public boolean canEdit() {
        if(isDynamic())
            return false;

        return !method.isLibrary();
    }

    public boolean cantEdit() {
        return !canEdit();
    }

    @Override
    public String toString() {
        return "{ " + caller + " -> " + method + " }";
    }
}
