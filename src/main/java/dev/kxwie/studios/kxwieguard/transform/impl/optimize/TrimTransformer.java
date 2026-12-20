package dev.kxwie.studios.kxwieguard.transform.impl.optimize;

import dev.kxwie.studios.kxwieguard.analysis.ref.ReferenceGraph;
import dev.kxwie.studios.kxwieguard.context.Context;
import dev.kxwie.studios.kxwieguard.exclude.Exclusions;
import dev.kxwie.studios.kxwieguard.transform.Setting;
import dev.kxwie.studios.kxwieguard.transform.Transformer;
import dev.kxwie.studios.kxwieguard.tree.impl.JClass;
import dev.kxwie.studios.kxwieguard.tree.impl.JField;
import dev.kxwie.studios.kxwieguard.tree.impl.JMethod;
import org.objectweb.asm.Type;
import org.objectweb.asm.tree.AnnotationNode;
import org.objectweb.asm.tree.LdcInsnNode;
import org.objectweb.asm.tree.MultiANewArrayInsnNode;
import org.objectweb.asm.tree.TypeInsnNode;

import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.function.Predicate;

public class TrimTransformer extends Transformer {
    private final Setting<Boolean> classes = setting("classes", true);
    private final Setting<Boolean> fields = setting("fields", true);
    private final Setting<Boolean> methods = setting("methods", true);

    private final Predicate<JClass> canTrimClass = e -> e.methods().isEmpty() && e.fields().isEmpty();

    public TrimTransformer() {
        super("Trim Transformer", "trim");
    }

    @Override
    public void transform(Context context) {
        var graph = context.referenceGraph().build();
        var referencedTypes = collectReferencedTypes(context);
        var toRemoveClasses = new HashSet<JClass>();

        for(var clazz : context.classes()) {
            if(Exclusions.TRIM.excluded(clazz))
                continue;

            var toRemoveMethods = new HashSet<JMethod>();
            var toRemoveFields = new HashSet<JField>();

            if(fields.value()) {
                for(var field : clazz.fields()) {
                    if(!canTrimField(graph, field))
                        continue;

                    if(Exclusions.TRIM.excluded(field))
                        continue;

                    toRemoveFields.add(field);
                    markChange();
                }
            }

            if(methods.value()) {
                for(var method : clazz.methods()) {
                    if(!canTrimMethod(graph, method))
                        continue;

                    if(Exclusions.TRIM.excluded(method))
                        continue;

                    toRemoveMethods.add(method);
                    markChange();
                }
            }

            toRemoveFields.forEach(clazz::remove);
            toRemoveMethods.forEach(clazz::remove);
            registerClass(toRemoveClasses, referencedTypes, clazz);
        }

        if (!toRemoveClasses.isEmpty()) {
            toRemoveClasses.forEach(e -> {
                context.classMap().remove(e.name());
                markChange();
            });
            context.hierarchy().build();
        }
    }

    private boolean canTrimMethod(ReferenceGraph graph, JMethod method) {
        if(cantEditMethod(method.owner(), method, false, false))
            return false;

        if(method.owner().isRecord())
            return false;

        if(!method.tree().isEmpty())
            return false;

        var refs = graph.refs(method).stream().filter(node -> node.caller() != node.method()).toList();
        return refs.isEmpty();
    }

    private boolean canTrimField(ReferenceGraph graph, JField field) {
        if (field.owner().isRecord() || field.owner().isEnum())
            return false;

        if (field.name().equals("serialVersionUID") && field.desc().equals("J"))
            return false;

        if (field.value() != null && field.isStatic() && field.isFinal())
            return false;

        return graph.refs(field).isEmpty();
    }

    private void registerClass(Set<JClass> toRemoveClasses, Set<String> referencedTypes, JClass clazz) {
        if(Exclusions.TRIM.excluded(clazz))
            return;

        if(referencedTypes.contains(clazz.name()))
            return;

        if(classes.value() && canTrimClass.test(clazz))
            toRemoveClasses.add(clazz);
    }

    private Set<String> collectReferencedTypes(Context context) {
        var refs = new HashSet<String>();
        for (var clazz : context.jarClasses()) {
            if (clazz.superName() != null)
                refs.add(clazz.superName());
            refs.addAll(clazz.interfaces());
            addAnnotations(refs, clazz.core().visibleAnnotations);
            addAnnotations(refs, clazz.core().invisibleAnnotations);

            for (var field : clazz.fields()) {
                addTypeDescriptor(refs, field.desc());
                addAnnotations(refs, field.core().visibleAnnotations);
                addAnnotations(refs, field.core().invisibleAnnotations);
            }

            for (var method : clazz.methods()) {
                var methodType = Type.getMethodType(method.desc());
                addType(refs, methodType.getReturnType());
                for (var arg : methodType.getArgumentTypes()) {
                    addType(refs, arg);
                }
                addAnnotations(refs, method.core().visibleAnnotations);
                addAnnotations(refs, method.core().invisibleAnnotations);

                for (var trap : method.traps()) {
                    if (trap.type != null)
                        refs.add(trap.type);
                }
                for (var insn : method.insns()) {
                    if (insn instanceof TypeInsnNode typeInsn) {
                        addInternalOrArray(refs, typeInsn.desc);
                    } else if (insn instanceof MultiANewArrayInsnNode multi) {
                        addTypeDescriptor(refs, multi.desc);
                    } else if (insn instanceof LdcInsnNode ldc && ldc.cst instanceof Type t) {
                        addType(refs, t);
                    }
                }
            }
        }
        return refs;
    }

    private static void addAnnotations(Set<String> refs, List<AnnotationNode> annotations) {
        if (annotations == null)
            return;
        for (var ann : annotations) {
            addTypeDescriptor(refs, ann.desc);
        }
    }

    private static void addInternalOrArray(Set<String> refs, String name) {
        if (name == null)
            return;
        if (name.startsWith("[")) {
            addTypeDescriptor(refs, name);
        } else {
            refs.add(name);
        }
    }

    private static void addTypeDescriptor(Set<String> refs, String desc) {
        if (desc == null || desc.isEmpty())
            return;
        addType(refs, Type.getType(desc));
    }

    private static void addType(Set<String> refs, Type type) {
        if (type == null)
            return;
        if (type.getSort() == Type.ARRAY) {
            addType(refs, type.getElementType());
        } else if (type.getSort() == Type.OBJECT) {
            refs.add(type.getInternalName());
        }
    }
}
