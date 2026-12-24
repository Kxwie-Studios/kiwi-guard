package dev.kxwie.studios.kiwiguard.classgen.impl;

import dev.kxwie.studios.kiwiguard.classgen.IClassGen;
import dev.kxwie.studios.kiwiguard.context.Context;
import dev.kxwie.studios.kiwiguard.property.Property;
import dev.kxwie.studios.kiwiguard.tree.impl.JClass;
import dev.kxwie.studios.kiwiguard.tree.impl.JField;
import dev.kxwie.studios.kiwiguard.tree.impl.JMethod;
import dev.kxwie.studios.kiwiguard.utils.InsnBuilder;
import org.objectweb.asm.Opcodes;
import org.objectweb.asm.Type;
import org.objectweb.asm.tree.LabelNode;

import java.security.SecureRandom;
import java.util.HashMap;
import java.util.Map;

public class SaltDispatcherClassGenerator implements IClassGen, Opcodes {
    private static final int PRIVATE_STATIC = ACC_PRIVATE | ACC_STATIC;
    private static final int PUBLIC_STATIC = ACC_PUBLIC | ACC_STATIC;
    private static final String MAP_TYPE = "Ljava/util/Map;";
    private static final SecureRandom random = new SecureRandom();

    private JField indyDispatcherClassField;
    private JClass indyClass;
    private JClass clazz;

    private final Map<JClass, Integer> fakeValues = new HashMap<>();

    @Override
    public JClass create(Context context) {
        fakeValues.clear();
        indyClass = null;
        clazz = context.createClass("java/lang/Object", ACC_PUBLIC);
        var classValues         = clazz.createField(PRIVATE_STATIC, context.dictionary().newFieldName(clazz, MAP_TYPE), MAP_TYPE);
        var initializedValues   = clazz.createField(PRIVATE_STATIC, context.dictionary().newFieldName(clazz, MAP_TYPE), MAP_TYPE);
        indyDispatcherClassField = clazz.createField(PUBLIC_STATIC, context.dictionary().newFieldName(clazz, "Ljava/lang/Class;"), "Ljava/lang/Class;");

        var hasher = generateHasher(context);
        var initializerMethod = addClassValueInit(context, clazz, classValues);
        var retriever = createRetrieverMethod(context, classValues, initializedValues, hasher);
        var retrieverOrder = createOrderedRetrieverMethod(context, classValues, initializedValues, hasher);

        initialize(context, retriever, retrieverOrder);
        initializeFields(classValues, initializedValues, initializerMethod);
        return clazz;
    }

    public void initialize(Context context, JMethod retriever, JMethod retrieverOrder) {
        for(var c : context.classes()) {
            if(!c.hasSalt())
                continue;

            var list = new InsnBuilder();
            if(c.hasFirstInitializerClass() && c.getFirstInitializerClass().hasSalt()) {
                
                list.label(new LabelNode())
                        .method(INVOKESTATIC, "java/lang/invoke/MethodHandles", "lookup", "()Ljava/lang/invoke/MethodHandles$Lookup;").addProps(context, Property.IGNORE_REF_OBFUSCATION)
                        .method(INVOKEVIRTUAL, "java/lang/invoke/MethodHandles$Lookup", "lookupClass", "()Ljava/lang/Class;").addProps(context, Property.IGNORE_REF_OBFUSCATION)
                        
                        ._int(fakeValues.get(c)).addProps(context, Property.IGNORE_INTEGER)
                        .method(INVOKESTATIC, clazz.name(), retrieverOrder.name(), retrieverOrder.desc()).addProps(context, Property.IGNORE_REF_OBFUSCATION)
                        .add(c.salt().store());
            } else {
                list.label(new LabelNode())
                        .method(INVOKESTATIC, "java/lang/invoke/MethodHandles", "lookup", "()Ljava/lang/invoke/MethodHandles$Lookup;").addProps(context, Property.IGNORE_REF_OBFUSCATION)
                        .method(INVOKEVIRTUAL, "java/lang/invoke/MethodHandles$Lookup", "lookupClass", "()Ljava/lang/Class;").addProps(context, Property.IGNORE_REF_OBFUSCATION)
                        
                        ._int(fakeValues.get(c)).addProps(context, Property.IGNORE_INTEGER)
                        .method(INVOKESTATIC, clazz.name(), retriever.name(), retriever.desc()).addProps(context, Property.IGNORE_REF_OBFUSCATION)
                        .add(c.salt().store());
            }

            var clinit = c.findOrCreateClinit();
            clinit.setSafeInsn(list.result().getLast());
            clinit.insns().insert(list.result());
        }
    }

    private void initializeFields(JField classValues, JField initializedValues, JMethod initializerMethod) {
        var clinit = clazz.findOrCreateClinit();

        var builder = new InsnBuilder();
        builder.label(new LabelNode())
                .type(NEW, "java/util/HashMap")
                .dup()
                .method(INVOKESPECIAL, "java/util/HashMap", "<init>", "()V")
                .field(PUTSTATIC, clazz.name(), classValues.name(), classValues.desc())

                .label(new LabelNode())
                .type(NEW, "java/util/concurrent/ConcurrentHashMap")
                .dup()
                .method(INVOKESPECIAL, "java/util/concurrent/ConcurrentHashMap", "<init>", "()V")
                .field(PUTSTATIC, clazz.name(), initializedValues.name(), initializedValues.desc())

                .label(new LabelNode())
                .method(INVOKESTATIC, clazz.name(), initializerMethod.name(), initializerMethod.desc());

        clinit.insns().insert(builder.result());
    }

    private JMethod createOrderedRetrieverMethod(Context context, JField classValues, JField initializedValues, JMethod hasher) {
        var desc = "(Ljava/lang/Object;I)I";
        var method = clazz.createMethod(PUBLIC_STATIC, context.dictionary().newMethodName(clazz, desc), desc);

        var objLocal = method.allocVar();
        var nLocal = method.allocVar(Type.INT_TYPE);

        var traces = method.allocVar();
        var idxVar = method.allocVar(Type.INT_TYPE);
        var callerSalt = method.allocVar(Type.INT_TYPE);
        var foundVal = method.allocVar();
        var hash = method.allocVar(Type.INT_TYPE);

        var loopLabel = new LabelNode();
        var nextLabel = new LabelNode();
        var doneLoop = new LabelNode();

        var body = new InsnBuilder(method.insns());
        body.add(new LabelNode())
                .type(NEW, "java/lang/Throwable")
                .dup()
                .method(INVOKESPECIAL, "java/lang/Throwable", "<init>", "()V")
                .method(INVOKEVIRTUAL, "java/lang/Throwable", "getStackTrace", "()[Ljava/lang/StackTraceElement;")
                ._var(ASTORE, traces)

                ._int(0)
                ._var(ISTORE, callerSalt)
                ._int(1)
                ._var(ISTORE, idxVar)

                .label(loopLabel)
                ._var(ILOAD, idxVar)
                ._var(ALOAD, traces)
                .arraylength()
                .jump(IF_ICMPGE, doneLoop)

                .field(GETSTATIC, clazz.name(), initializedValues.name(), initializedValues.desc())
                ._var(ALOAD, traces)
                ._var(ILOAD, idxVar)
                .aaload()
                .method(INVOKEVIRTUAL, "java/lang/StackTraceElement", "getClassName", "()Ljava/lang/String;")
                .method(INVOKESTATIC, clazz.name(), hasher.name(), hasher.desc())
                .method(INVOKESTATIC, "java/lang/Long", "valueOf", "(J)Ljava/lang/Long;")
                .method(INVOKEINTERFACE, "java/util/Map", "get", "(Ljava/lang/Object;)Ljava/lang/Object;")
                ._var(ASTORE, foundVal)

                ._var(ALOAD, foundVal)
                .jump(IFNULL, nextLabel)

                ._var(ALOAD, foundVal)
                .type(CHECKCAST, "java/lang/Integer")
                .method(INVOKEVIRTUAL, "java/lang/Integer", "intValue", "()I")
                ._var(ISTORE, callerSalt)
                ._goto(doneLoop)

                .label(nextLabel)
                .iinc(idxVar, 1)
                ._goto(loopLabel)

                .label(doneLoop)
                .field(GETSTATIC, clazz.name(), classValues.name(), classValues.desc())
                ._var(ALOAD, objLocal)
                .type(CHECKCAST, "java/lang/Class")
                .method(INVOKEVIRTUAL, "java/lang/Class", "getName", "()Ljava/lang/String;")
                .method(INVOKESTATIC, clazz.name(), hasher.name(), hasher.desc())
                .method(INVOKESTATIC, "java/lang/Long", "valueOf", "(J)Ljava/lang/Long;")
                .method(INVOKEINTERFACE, "java/util/Map", "get", "(Ljava/lang/Object;)Ljava/lang/Object;")
                .type(CHECKCAST, "java/lang/Integer")
                .method(INVOKEVIRTUAL, "java/lang/Integer", "intValue", "()I")

                ._var(ILOAD, nLocal)
                .ixor()
                ._var(ILOAD, callerSalt)
                .ixor()
                ._var(ISTORE, hash)

                .label(new LabelNode())
                .field(GETSTATIC, clazz.name(), initializedValues.name(), initializedValues.desc())
                ._var(ALOAD, objLocal)
                .type(CHECKCAST, "java/lang/Class")
                .method(INVOKEVIRTUAL, "java/lang/Class", "getName", "()Ljava/lang/String;")
                .method(INVOKESTATIC, clazz.name(), hasher.name(), hasher.desc())
                .method(INVOKESTATIC, "java/lang/Long", "valueOf", "(J)Ljava/lang/Long;")
                ._var(ILOAD, hash)
                .method(INVOKESTATIC, "java/lang/Integer", "valueOf", "(I)Ljava/lang/Integer;")
                .method(INVOKEINTERFACE, "java/util/Map", "put", "(Ljava/lang/Object;Ljava/lang/Object;)Ljava/lang/Object;")
                .pop()

                .label(new LabelNode())
                ._var(ILOAD, hash)
                ._ireturn();

        return method;
    }

    private JMethod createRetrieverMethod(Context context, JField classValues, JField initializedValues, JMethod hasher) {
        var desc = "(Ljava/lang/Object;I)I";
        var method = clazz.createMethod(PUBLIC_STATIC, context.dictionary().newMethodName(clazz, desc), desc);

        var objLocal = method.allocVar();
        var nLocal = method.allocVar(Type.INT_TYPE);

        
        var body = new InsnBuilder(method.insns());
        body.add(new LabelNode())
                .field(GETSTATIC, clazz.name(), classValues.name(), classValues.desc())
                ._var(ALOAD, objLocal)
                .type(CHECKCAST, "java/lang/Class")
                .method(INVOKEVIRTUAL, "java/lang/Class", "getName", "()Ljava/lang/String;")
                .method(INVOKESTATIC, clazz.name(), hasher.name(), hasher.desc())
                .method(INVOKESTATIC, "java/lang/Long", "valueOf", "(J)Ljava/lang/Long;")
                .method(INVOKEINTERFACE, "java/util/Map", "get", "(Ljava/lang/Object;)Ljava/lang/Object;")
                .type(CHECKCAST, "java/lang/Integer")
                .method(INVOKEVIRTUAL, "java/lang/Integer", "intValue", "()I")
                ._var(ILOAD, nLocal)
                .ixor()
                .dup()
                .method(INVOKESTATIC, "java/lang/Integer", "valueOf", "(I)Ljava/lang/Integer;")
                ._var(ALOAD, objLocal)
                .type(CHECKCAST, "java/lang/Class")
                .method(INVOKEVIRTUAL, "java/lang/Class", "getName", "()Ljava/lang/String;")
                .method(INVOKESTATIC, clazz.name(), hasher.name(), hasher.desc())
                .method(INVOKESTATIC, "java/lang/Long", "valueOf", "(J)Ljava/lang/Long;")
                .swap()
                .field(GETSTATIC, clazz.name(), initializedValues.name(), initializedValues.desc())
                .dup_x2()
                .pop()
                .method(INVOKEINTERFACE, "java/util/Map", "put", "(Ljava/lang/Object;Ljava/lang/Object;)Ljava/lang/Object;")
                .pop()
                ._ireturn();

        return method;
    }

    private JMethod addClassValueInit(Context context, JClass clazz, JField classValues) {
        var rng = context.random("saltDispatcher");
        var salted = context.classes().stream().filter(JClass::hasSalt).toList();
        var method = clazz.createMethod(PRIVATE_STATIC, context.dictionary().newMethodName(clazz, "()V"), "()V");
        var rootBody = new InsnBuilder(method.insns());
        final int chunkSize = 500;

        for (int start = 0; start < salted.size(); start += chunkSize) {
            int end = Math.min(start + chunkSize, salted.size());
            var chunkMethod = clazz.createMethod(PRIVATE_STATIC, context.dictionary().newMethodName(clazz, "()V"), "()V");
            var body = new InsnBuilder(chunkMethod.insns());
            body.add(new LabelNode())
                    .field(GETSTATIC, clazz.name(), classValues.name(), classValues.desc());

            for (int i = start; i < end; i++) {
                var c = salted.get(i);
                var fakeNum = rng.nextInt();
                int num;
                if (c.hasFirstInitializerClass() && c.getFirstInitializerClass().hasSalt()) {
                    var initializerClass = c.getFirstInitializerClass();
                    num = c.salt().value() ^ fakeNum ^ initializerClass.salt().value();
                } else {
                    num = c.salt().value() ^ fakeNum;
                }

                var str = c.name().replace('/', '.');
                body.dup()
                        ._long(hash(str)).method(INVOKESTATIC, "java/lang/Long", "valueOf", "(J)Ljava/lang/Long;")
                        ._int(num).method(INVOKESTATIC, "java/lang/Integer", "valueOf", "(I)Ljava/lang/Integer;")
                        .method(INVOKEINTERFACE, "java/util/Map", "put", "(Ljava/lang/Object;Ljava/lang/Object;)Ljava/lang/Object;")
                        .pop();

                fakeValues.put(c, fakeNum);
            }

            body.pop()._return();
            rootBody.method(INVOKESTATIC, clazz.name(), chunkMethod.name(), chunkMethod.desc());
        }

        rootBody._return();
        return method;
    }

    public void setIndyField(JClass indyClass) {
        this.indyClass = indyClass;
        if(clazz == null)
            return;

        var clinit = clazz.findOrCreateClinit();
        var builder = new InsnBuilder();
        if(indyClass != null) {
            builder.label(new LabelNode())
                    ._const(indyClass.type())
                    .field(PUTSTATIC, clazz.name(), indyDispatcherClassField.name(), indyDispatcherClassField.desc());
        }

        var last = clinit.insns().getLast();
        if (last != null) {
            clinit.insns().insertBefore(last, builder.result());
        } else {
            clinit.insns().add(builder.result());
        }
    }

    private JMethod generateHasher(Context context) {
        var desc = "(Ljava/lang/String;)J";
        var method = clazz.createMethod(PRIVATE_STATIC, context.dictionary().newMethodName(clazz, desc), desc);
        
        var strVar = method.allocVar();
        var hashVar = method.allocVar(Type.LONG_TYPE);
        var iVar = method.allocVar(Type.INT_TYPE);

        
        var loopLabel = new LabelNode();
        var endLabel = new LabelNode();

        var body = new InsnBuilder(method.insns());
        body.label(new LabelNode())
                ._long(0xcbf29ce484222325L)
                ._var(LSTORE, hashVar)

                .label(new LabelNode())
                ._int(0)
                ._var(ISTORE, iVar)

                .label(loopLabel)
                ._var(ILOAD, iVar)
                ._var(ALOAD, strVar)
                .method(INVOKEVIRTUAL, "java/lang/String", "length", "()I")
                .jump(IF_ICMPGE, endLabel)

                .label(new LabelNode())
                ._var(LLOAD, hashVar)
                ._var(ALOAD, strVar)
                ._var(ILOAD, iVar)
                .method(INVOKEVIRTUAL, "java/lang/String", "charAt", "(I)C")
                .i2l()
                .lxor()
                ._var(LSTORE, hashVar)

                .label(new LabelNode())
                ._var(LLOAD, hashVar)
                ._const(0x100000001b3L)
                .lmul()
                ._var(LSTORE, hashVar)

                .label(new LabelNode())
                .iinc(iVar, 1)
                ._goto(loopLabel)

                .label(endLabel)
                ._var(LLOAD, hashVar)
                ._lreturn();

        return method;
    }

    
    
    public static long hash(String s) {
        var hash = 0xcbf29ce484222325L;

        for(int i = 0; i < s.length(); i++) {
            hash ^= s.charAt(i);
            hash *= 0x100000001b3L;
        }

        return hash;
    }
}
