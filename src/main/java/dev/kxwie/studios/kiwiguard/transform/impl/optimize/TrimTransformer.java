package dev.kxwie.studios.kiwiguard.transform.impl.optimize;

import dev.kxwie.studios.kiwiguard.analysis.ref.ReferenceGraph;
import dev.kxwie.studios.kiwiguard.context.Context;
import dev.kxwie.studios.kiwiguard.exclude.Exclusions;
import dev.kxwie.studios.kiwiguard.transform.Setting;
import dev.kxwie.studios.kiwiguard.transform.Transformer;
import dev.kxwie.studios.kiwiguard.tree.impl.JClass;
import dev.kxwie.studios.kiwiguard.tree.impl.JField;
import dev.kxwie.studios.kiwiguard.tree.impl.JMethod;
import org.objectweb.asm.ConstantDynamic;
import org.objectweb.asm.Handle;
import org.objectweb.asm.Type;
import org.objectweb.asm.tree.AnnotationNode;
import org.objectweb.asm.tree.InvokeDynamicInsnNode;
import org.objectweb.asm.tree.LdcInsnNode;
import org.objectweb.asm.tree.MultiANewArrayInsnNode;
import org.objectweb.asm.tree.TypeInsnNode;

import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.function.Predicate;

public class TrimTransformer extends Transformer {
    private static final Set<String> SERIALIZATION_METHODS = Set.of(
            "writeObject(Ljava/io/ObjectOutputStream;)V",
            "readObject(Ljava/io/ObjectInputStream;)V",
            "readObjectNoData()V",
            "writeReplace()Ljava/lang/Object;",
            "readResolve()Ljava/lang/Object;"
    );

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
            if(clazz.isModule())
                continue;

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

        if(SERIALIZATION_METHODS.contains(method.name() + method.desc()))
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

        if (field.name().equals("serialPersistentFields") && field.desc().equals("[Ljava/io/ObjectStreamField;"))
            return false;

        if (field.value() != null && field.isStatic() && field.isFinal())
            return false;

        return graph.refs(field).isEmpty();
    }

    private void registerClass(Set<JClass> toRemoveClasses, Set<String> referencedTypes, JClass clazz) {
        if(clazz.isModule())
            return;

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
            if (clazz.core().nestHostClass != null)
                refs.add(clazz.core().nestHostClass);
            if (clazz.core().nestMembers != null)
                refs.addAll(clazz.core().nestMembers);
            if (clazz.core().permittedSubclasses != null)
                refs.addAll(clazz.core().permittedSubclasses);
            if (clazz.core().outerClass != null)
                refs.add(clazz.core().outerClass);
            if (clazz.core().module != null) {
                var mod = clazz.core().module;
                if (mod.mainClass != null)
                    refs.add(mod.mainClass);
                if (mod.uses != null)
                    refs.addAll(mod.uses);
                if (mod.provides != null) {
                    for (var prov : mod.provides) {
                        if (prov.service != null)
                            refs.add(prov.service);
                        if (prov.providers != null)
                            refs.addAll(prov.providers);
                    }
                }
            }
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
                    } else if (insn instanceof LdcInsnNode ldc) {
                        addConstantRef(refs, ldc.cst);
                    } else if (insn instanceof InvokeDynamicInsnNode indy) {
                        addTypeDescriptor(refs, indy.desc);
                        addHandleRef(refs, indy.bsm);
                        if (indy.bsmArgs != null) {
                            for (var arg : indy.bsmArgs) {
                                addConstantRef(refs, arg);
                            }
                        }
                    }
                }
            }
        }
        return refs;
    }

    private static void addConstantRef(Set<String> refs, Object cst) {
        if (cst instanceof Type t) {
            addType(refs, t);
        } else if (cst instanceof Handle h) {
            addHandleRef(refs, h);
        } else if (cst instanceof ConstantDynamic cd) {
            addTypeDescriptor(refs, cd.getDescriptor());
            addHandleRef(refs, cd.getBootstrapMethod());
            for (int i = 0; i < cd.getBootstrapMethodArgumentCount(); i++) {
                addConstantRef(refs, cd.getBootstrapMethodArgument(i));
            }
        }
    }

    private static void addHandleRef(Set<String> refs, Handle handle) {
        if (handle == null)
            return;
        addInternalOrArray(refs, handle.getOwner());
        addTypeDescriptor(refs, handle.getDesc());
    }

    private static void addAnnotations(Set<String> refs, List<AnnotationNode> annotations) {
        if (annotations == null)
            return;
        for (var ann : annotations) {
            addTypeDescriptor(refs, ann.desc);
            if (ann.values != null) {
                for (int i = 1; i < ann.values.size(); i += 2) {
                    addAnnotationValue(refs, ann.values.get(i));
                }
            }
        }
    }

    private static void addAnnotationValue(Set<String> refs, Object val) {
        if (val instanceof Type t) {
            addType(refs, t);
        } else if (val instanceof String[] enumVal && enumVal.length >= 1) {
            addTypeDescriptor(refs, enumVal[0]);
        } else if (val instanceof AnnotationNode nested) {
            addAnnotations(refs, List.of(nested));
        } else if (val instanceof List<?> list) {
            for (var item : list) {
                addAnnotationValue(refs, item);
            }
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
        if (desc.startsWith("(")) {
            var mt = Type.getMethodType(desc);
            addType(refs, mt.getReturnType());
            for (var a : mt.getArgumentTypes()) {
                addType(refs, a);
            }
            return;
        }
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
