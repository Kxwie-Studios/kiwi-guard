package dev.kxwie.studios.kxwieguard.analysis.ref;

import dev.kxwie.studios.kxwieguard.context.Context;
import dev.kxwie.studios.kxwieguard.tree.impl.JClass;
import dev.kxwie.studios.kxwieguard.tree.impl.JField;
import dev.kxwie.studios.kxwieguard.tree.impl.JMethod;
import org.objectweb.asm.ConstantDynamic;
import org.objectweb.asm.Handle;
import org.objectweb.asm.Opcodes;
import org.objectweb.asm.Type;
import org.objectweb.asm.tree.*;

import java.util.HashSet;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;


public class ReferenceGraph {
    private final Context context;
    private final Map<JMethod, Set<MethodCallNode>> methodReferences;
    private final Map<JField, Set<FieldCallNode>> fieldReferences;

    private final Map<JMethod, Set<MethodCallNode>> methodReferencesIn;
    private final Map<JMethod, Set<FieldCallNode>> fieldReferencesIn;

    public ReferenceGraph(Context context) {
        this.context = context;

        this.methodReferences = new ConcurrentHashMap<>();
        this.fieldReferences = new ConcurrentHashMap<>();

        this.methodReferencesIn = new ConcurrentHashMap<>();
        this.fieldReferencesIn = new ConcurrentHashMap<>();
    }

    public ReferenceGraph build() {
        this.clear();

        for(var clazz : context.jarClasses()) {
            for(var method : clazz.methods()) {
                buildInMethod(clazz, method);
            }
        }

        return this;
    }

    public Set<MethodCallNode> refs(JMethod method) {
        return methodReferences.computeIfAbsent(method, ignored -> new HashSet<>());
    }

    public Set<FieldCallNode> refs(JField field) {
        return fieldReferences.computeIfAbsent(field, ignored -> new HashSet<>());
    }

    public Set<MethodCallNode> methodRefsIn(JMethod method) {
        return methodReferencesIn.computeIfAbsent(method, ignored -> new HashSet<>());
    }

    public Set<FieldCallNode> fieldRefsIn(JMethod method) {
        return fieldReferencesIn.computeIfAbsent(method, ignored -> new HashSet<>());
    }

    private void buildInMethod(JClass clazz, JMethod caller) {
        for(var insn : caller.insns()) {
            switch (insn) {
                case MethodInsnNode call -> {
                    if(call.owner.startsWith("["))
                        break;

                    var node = construct(clazz, caller, insn, call.owner, call.name, call.desc);
                    if(node == null)
                        break;

                    add(node);
                }
                case InvokeDynamicInsnNode indy -> {
                    handleHandle(clazz, caller, insn, indy.bsm);

                    if ("java/lang/invoke/LambdaMetafactory".equals(indy.bsm.getOwner())
                            && indy.bsmArgs != null
                            && indy.bsmArgs.length >= 1
                            && indy.bsmArgs[0] instanceof Type samMethodType) {
                        var samOwner = Type.getReturnType(indy.desc);
                        if (samOwner.getSort() == Type.OBJECT) {
                            var samNode = construct(clazz, caller, insn, samOwner.getInternalName(), indy.name, samMethodType.getDescriptor());
                            if (samNode != null) {
                                add(samNode);
                            }
                        }
                    }

                    for(var arg : indy.bsmArgs) {
                        if(!(arg instanceof Handle h))
                            continue;

                        handleHandle(clazz, caller, insn, h);
                    }
                }
                case LdcInsnNode ldc when ldc.cst instanceof ConstantDynamic condy -> {
                    handleHandle(clazz, caller, insn, condy.getBootstrapMethod());

                    for(int i = 0; i < condy.getBootstrapMethodArgumentCount(); i++) {
                        var arg = condy.getBootstrapMethodArgument(i);
                        if(!(arg instanceof Handle h))
                            continue;

                        handleHandle(clazz, caller, insn, h);
                    }
                }
                case LdcInsnNode ldc when ldc.cst instanceof Handle h -> {
                    handleHandle(clazz, caller, insn, h);
                }
                case FieldInsnNode field -> {
                    var node = constructField(clazz, caller, insn, field.owner, field.name, field.desc);
                    if(node == null)
                        break;

                    add(node);
                }
                default -> {}
            }
        }
    }

    private void handleHandle(JClass callerClass, JMethod caller, AbstractInsnNode insn, Handle handle) {
        int tag = handle.getTag();
        if (tag == Opcodes.H_GETFIELD || tag == Opcodes.H_GETSTATIC
                || tag == Opcodes.H_PUTFIELD || tag == Opcodes.H_PUTSTATIC) {
            var fieldNode = constructField(callerClass, caller, insn, handle.getOwner(), handle.getName(), handle.getDesc());
            if (fieldNode != null) {
                add(fieldNode);
            }
            return;
        }

        var node = construct(callerClass, caller, insn, handle.getOwner(), handle.getName(), handle.getDesc());
        if(node == null)
            return;

        add(node);
    }

    private void add(FieldCallNode node) {
        fieldReferences.computeIfAbsent(node.field(), ignored -> new HashSet<>()).add(node);
        fieldReferencesIn.computeIfAbsent(node.caller(), ignored -> new HashSet<>()).add(node);
    }

    private void add(MethodCallNode node) {
        methodReferences.computeIfAbsent(node.method(), ignored -> new HashSet<>()).add(node);
        methodReferencesIn.computeIfAbsent(node.caller(), ignored -> new HashSet<>()).add(node);
    }

    public void clear() {
        fieldReferencesIn.clear();
        fieldReferences.clear();

        methodReferencesIn.clear();
        methodReferences.clear();
    }

    private FieldCallNode constructField(JClass callerClass, JMethod caller, AbstractInsnNode insn, String ownerName, String name, String desc) {
        if (ownerName == null || ownerName.startsWith("[") || !context.hasClass(ownerName))
            return null;

        var owner = context.forName(ownerName);
        var field = owner.findFieldFull(context, name, desc);
        if(field == null)
            return null;

        return new FieldCallNode(callerClass, caller, field, insn);
    }

    private MethodCallNode construct(JClass callerClass, JMethod caller, AbstractInsnNode insn, String ownerName, String name, String desc) {
        if (ownerName == null || ownerName.startsWith("[") || !context.hasClass(ownerName))
            return null;

        var owner = context.forName(ownerName);
        var method = owner.findMethodFull(context, name, desc);
        if (method == null)
            return null;

        return new MethodCallNode(callerClass, caller, method, insn);
    }
}
