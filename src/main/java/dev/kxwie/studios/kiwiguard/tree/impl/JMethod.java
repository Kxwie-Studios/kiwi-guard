package dev.kxwie.studios.kiwiguard.tree.impl;

import dev.kxwie.studios.kiwiguard.analysis.flow.graph.Block;
import dev.kxwie.studios.kiwiguard.analysis.flow.graph.ControlFlowGraph;
import dev.kxwie.studios.kiwiguard.analysis.interpreter.SimpleAnalyzer;
import dev.kxwie.studios.kiwiguard.analysis.interpreter.SimpleFrame;
import dev.kxwie.studios.kiwiguard.analysis.interpreter.SimpleInterpreter;
import dev.kxwie.studios.kiwiguard.analysis.interpreter.SimpleValue;
import dev.kxwie.studios.kiwiguard.context.Context;
import dev.kxwie.studios.kiwiguard.log.Logger;
import dev.kxwie.studios.kiwiguard.property.PropertyContainer;
import dev.kxwie.studios.kiwiguard.salt.ISaltable;
import dev.kxwie.studios.kiwiguard.salt.impl.MethodSalt;
import dev.kxwie.studios.kiwiguard.tree.IAccessFlags;
import dev.kxwie.studios.kiwiguard.tree.IHierarchical;
import org.objectweb.asm.Type;
import org.objectweb.asm.tree.*;
import org.objectweb.asm.tree.analysis.AnalyzerException;
import org.objectweb.asm.tree.analysis.Frame;

import java.security.SecureRandom;
import java.util.*;


public class JMethod implements IAccessFlags, ISaltable<MethodSalt>, IHierarchical<JMethod> {
    private static final SecureRandom random = new SecureRandom();
    private JClass owner;
    private MethodNode core;
    private final PropertyContainer properties;
    private MethodSalt salt;
    private int seed;

    private boolean library;
    private final String originalName, originalDesc;
    private final int originalMinLine, originalMaxLine;

    private Set<JMethod> parents, children;
    private AbstractInsnNode safeInsn;

    public JMethod(MethodNode core) {
        this.properties = new PropertyContainer();
        this.library = false;

        this.originalName = core.name;
        this.originalDesc = core.desc;
        this.seed = random.nextInt();

        int minL = Integer.MAX_VALUE;
        int maxL = -1;
        if (core.instructions != null) {
            for (var insn : core.instructions) {
                if (insn instanceof LineNumberNode lnn && lnn.line > 0) {
                    if (lnn.line < minL) minL = lnn.line;
                    if (lnn.line > maxL) maxL = lnn.line;
                }
            }
        }
        this.originalMinLine = maxL >= 0 ? minL : -1;
        this.originalMaxLine = maxL;

        this.setCore(core);
    }

    public void insertSafe(InsnList list) {
        if(safeInsn == null) {
            insns().insert(list);
        } else {
            insns().insert(safeInsn, list);
        }
    }

    public AbstractInsnNode safeInsn() {
        return safeInsn;
    }

    public AbstractInsnNode setSafeInsn(AbstractInsnNode insn) {
        this.safeInsn = insn;
        return safeInsn;
    }

    public String originalName() {
        return originalName;
    }

    public String originalDesc() {
        return originalDesc;
    }

    public int originalMinLine() {
        return originalMinLine;
    }

    public int originalMaxLine() {
        return originalMaxLine;
    }

    public int currentMinLine() {
        int minL = Integer.MAX_VALUE;
        if (core.instructions != null) {
            for (var insn : core.instructions) {
                if (insn instanceof LineNumberNode lnn && lnn.line > 0 && lnn.line < minL) {
                    minL = lnn.line;
                }
            }
        }
        return minL == Integer.MAX_VALUE ? -1 : minL;
    }

    public int currentMaxLine() {
        int maxL = -1;
        if (core.instructions != null) {
            for (var insn : core.instructions) {
                if (insn instanceof LineNumberNode lnn && lnn.line > maxL) {
                    maxL = lnn.line;
                }
            }
        }
        return maxL;
    }

    public int allocParameter(Type type) {
        int argSize = Arrays.stream(args()).mapToInt(Type::getSize).sum();
        int spot = isStatic() ? argSize : argSize + 1;

        if (localVariables() != null) {
            for (var lv : localVariables()) {
                if (lv.index >= spot)
                    lv.index += type.getSize();
            }
        }

        for (var insn : insns()) {
            if (insn instanceof VarInsnNode v) {
                if (v.var >= spot)
                    v.var += type.getSize();
            } else if (insn instanceof IincInsnNode v) {
                if (v.var >= spot)
                    v.var += type.getSize();
            }
        }

        shiftLocalVarAnnotations(core.visibleLocalVariableAnnotations, spot, type.getSize());
        shiftLocalVarAnnotations(core.invisibleLocalVariableAnnotations, spot, type.getSize());

        if (salt != null && salt.local() >= spot) {
            salt.updateVar(salt.local() + type.getSize());
        }

        if (core.parameters != null) {
            core.parameters.add(new ParameterNode(null, org.objectweb.asm.Opcodes.ACC_SYNTHETIC));
        }
        int newParamCount = args().length + 1;
        if (core.visibleParameterAnnotations != null) {
            core.visibleParameterAnnotations = Arrays.copyOf(core.visibleParameterAnnotations, newParamCount);
            if (core.visibleAnnotableParameterCount > 0) {
                core.visibleAnnotableParameterCount = newParamCount;
            }
        }
        if (core.invisibleParameterAnnotations != null) {
            core.invisibleParameterAnnotations = Arrays.copyOf(core.invisibleParameterAnnotations, newParamCount);
            if (core.invisibleAnnotableParameterCount > 0) {
                core.invisibleAnnotableParameterCount = newParamCount;
            }
        }
        if(signature() != null) {
            core.signature = signature().replace(")", type.getDescriptor() + ")");
        }
        core.desc = desc().replace(")", type.getDescriptor() + ")");
        core.maxLocals += type.getSize();
        return spot;
    }

    public int argSlots() {
        int slots = isStatic() ? 0 : 1;
        for (var a : args()) {
            slots += a.getSize();
        }
        return slots;
    }

    private static void shiftLocalVarAnnotations(List<LocalVariableAnnotationNode> annotations, int spot, int delta) {
        if (annotations == null)
            return;
        for (var ann : annotations) {
            if (ann.index == null)
                continue;
            for (int i = 0; i < ann.index.size(); i++) {
                int idx = ann.index.get(i);
                if (idx >= spot) {
                    ann.index.set(i, idx + delta);
                }
            }
        }
    }

    public Type returnType() {
        return Type.getReturnType(desc());
    }

    public Type[] args() {
        return Type.getArgumentTypes(desc());
    }

    public int allocVar() {
        return allocVar(Type.getObjectType("java/lang/Object"));
    }

    public int allocVar(Type type) {
        var slot = maxLocals();
        setMaxLocals(maxLocals() + type.getSize());
        return slot;
    }

    public int maxLocals() {
        return core.maxLocals;
    }

    public void setMaxLocals(int maxLocals) {
        core.maxLocals = maxLocals;
    }

    public int maxStack() {
        return core.maxStack;
    }

    public void makeSalt(int value, int local) {
        this.salt = new MethodSalt(value, local);
    }

    @Override
    public boolean hasSalt() {
        return salt != null;
    }

    @Override
    public MethodSalt salt() {
        return salt;
    }

    public int seed() {
        return seed;
    }

    public void setSeed(int seed) {
        this.seed = seed;
    }

    @Override
    public boolean canSalt(Block block) {
        if(!hasSalt()) return false;
        return block.isInitialized(salt.local());
    }

    @Override
    public boolean canSalt(Frame<SimpleValue> frame) {
        if(frame == null) return false;
        if(!hasSalt()) return false;
        int local = salt.local();
        if(local < 0 || local >= frame.getLocals()) return false;

        return !frame.getLocal(local).isUninitialized();
    }

    public PropertyContainer properties() {
        return properties;
    }

    public void setLibrary() {
        this.library = true;
    }

    public boolean isLibrary() {
        return library;
    }

    public void setCore(MethodNode core) {
        this.core = core;

        this.parents = new HashSet<>();
        this.children = new HashSet<>();
    }

    public void setOwner(JClass owner) {
        this.owner = owner;
    }

    public JClass owner() {
        return owner;
    }

    public boolean isSpecial() {
        return name().startsWith("<");
    }

    @Override
    public Set<JMethod> parents() {
        return parents;
    }

    @Override
    public Set<JMethod> children() {
        return children;
    }

    @Override
    public boolean isNonHierarchical() {
        return isPrivate() || isStatic() || isSpecial();
    }

    public MethodNode core() {
        return core;
    }

    @Override
    public int access() {
        return core.access;
    }

    @Override
    public void setAccess(int flags) {
        core.access = flags;
    }

    public String name() {
        return core.name;
    }

    public String desc() {
        return core.desc;
    }

    public String signature() {
        return core.signature;
    }

    public List<TryCatchBlockNode> traps() {
        if(core.tryCatchBlocks == null)
            core.tryCatchBlocks = new ArrayList<>();

        return core.tryCatchBlocks;
    }

    public List<LocalVariableNode> localVariables() {
        if(core.localVariables == null)
            core.localVariables = new ArrayList<>();

        return core.localVariables;
    }

    public InsnList insns() {
        return core.instructions;
    }

    public ControlFlowGraph createFlowGraph(Context context) {
        return new ControlFlowGraph(context, this).build();
    }

    public Map<AbstractInsnNode, SimpleFrame> frames(Context context) {
        try {
            var frameArr = new SimpleAnalyzer(new SimpleInterpreter(context, this)).analyzeAndComputeMaxs(owner.name(), core);
            var frames = new HashMap<AbstractInsnNode, SimpleFrame>();

            for(int i = 0; i < insns().size(); i++) {
                var insn = insns().get(i);
                var frame = frameArr[i];
                if(frame == null)
                    continue;

                frames.put(insn, SimpleFrame.of(frame));
            }

            return frames;
        } catch (AnalyzerException e) {
            Logger.error("Error analyzing frames in (%s): %s", fullOriginalName(), e.getLocalizedMessage());
            return null;
        }
    }

    public String simpleName() {
        return "%s%s".formatted(name(), desc());
    }

    public String simpleOriginalName() {
        return "%s%s".formatted(originalName, originalDesc);
    }

    public String fullOriginalName() {
        return "%s.%s".formatted(owner.originalName(), simpleOriginalName());
    }

    public String fullName() {
        return "%s.%s".formatted(owner, simpleName());
    }

    @Override
    public String toString() {
        return fullName();
    }
}
