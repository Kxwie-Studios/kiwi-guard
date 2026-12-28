package dev.kxwie.studios.kiwiguard;

import dev.kxwie.studios.kiwiguard.context.Context;
import dev.kxwie.studios.kiwiguard.file.mapping.ProguardRetracer;
import dev.kxwie.studios.kiwiguard.transform.impl.data.ints.IntegerEncryptTransformer;
import dev.kxwie.studios.kiwiguard.transform.impl.flow.ControlFlowFlatteningTransformer;
import dev.kxwie.studios.kiwiguard.transform.impl.optimize.TrimTransformer;
import dev.kxwie.studios.kiwiguard.transform.impl.rename.ClassRenameTransformer;
import dev.kxwie.studios.kiwiguard.transform.impl.rename.FieldRenameTransformer;
import dev.kxwie.studios.kiwiguard.transform.impl.rename.MethodRenameTransformer;
import dev.kxwie.studios.kiwiguard.transform.impl.salt.ClassSaltTransformer;
import dev.kxwie.studios.kiwiguard.transform.impl.salt.MethodSaltTransformer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.objectweb.asm.ClassReader;
import org.objectweb.asm.ClassWriter;
import org.objectweb.asm.Opcodes;
import org.objectweb.asm.tree.ClassNode;

import java.io.File;
import java.io.FileOutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.jar.JarEntry;
import java.util.jar.JarFile;
import java.util.jar.JarOutputStream;

import static org.junit.jupiter.api.Assertions.*;

class KiwiGuardV25Test implements Opcodes {

    @BeforeEach
    void resetBefore() {
        Context.resetGlobalState();
        Context.setWorkspaceDir(new File("workspace"));
    }

    @AfterEach
    void resetAfter() {
        Context.resetGlobalState();
        Context.setWorkspaceDir(new File("workspace"));
    }

    @Test
    void trimPreservesSerializationHooksAndSerialPersistentFields(@TempDir Path tmp) throws Exception {
        Path inJar = tmp.resolve("ser-in.jar");
        Path outJar = tmp.resolve("ser-out.jar");

        var cw = new ClassWriter(ClassWriter.COMPUTE_MAXS | ClassWriter.COMPUTE_FRAMES);
        cw.visit(V17, ACC_PUBLIC, "demo/SerBox", null, "java/lang/Object", new String[]{"java/io/Serializable"});
        cw.visitField(ACC_PRIVATE | ACC_STATIC | ACC_FINAL, "serialVersionUID", "J", null, 1L).visitEnd();
        cw.visitField(ACC_PRIVATE | ACC_STATIC | ACC_FINAL, "serialPersistentFields", "[Ljava/io/ObjectStreamField;", null, null).visitEnd();
        var init = cw.visitMethod(ACC_PUBLIC, "<init>", "()V", null, null);
        init.visitCode();
        init.visitVarInsn(ALOAD, 0);
        init.visitMethodInsn(INVOKESPECIAL, "java/lang/Object", "<init>", "()V", false);
        init.visitInsn(RETURN);
        init.visitMaxs(1, 1);
        init.visitEnd();

        var writeObj = cw.visitMethod(ACC_PRIVATE, "writeObject", "(Ljava/io/ObjectOutputStream;)V", null, new String[]{"java/io/IOException"});
        writeObj.visitCode();
        writeObj.visitVarInsn(ALOAD, 1);
        writeObj.visitMethodInsn(INVOKEVIRTUAL, "java/io/ObjectOutputStream", "defaultWriteObject", "()V", false);
        writeObj.visitInsn(RETURN);
        writeObj.visitMaxs(1, 2);
        writeObj.visitEnd();

        var readObj = cw.visitMethod(ACC_PRIVATE, "readObject", "(Ljava/io/ObjectInputStream;)V", null, new String[]{"java/io/IOException", "java/lang/ClassNotFoundException"});
        readObj.visitCode();
        readObj.visitVarInsn(ALOAD, 1);
        readObj.visitMethodInsn(INVOKEVIRTUAL, "java/io/ObjectInputStream", "defaultReadObject", "()V", false);
        readObj.visitInsn(RETURN);
        readObj.visitMaxs(1, 2);
        readObj.visitEnd();

        var unusedPriv = cw.visitMethod(ACC_PRIVATE, "deadHelper", "()V", null, null);
        unusedPriv.visitCode();
        unusedPriv.visitInsn(RETURN);
        unusedPriv.visitMaxs(0, 1);
        unusedPriv.visitEnd();
        cw.visitEnd();

        try (var jos = new JarOutputStream(new FileOutputStream(inJar.toFile()))) {
            jos.putNextEntry(new JarEntry("demo/SerBox.class"));
            jos.write(cw.toByteArray());
            jos.closeEntry();
        }

        ObfuscatorTestHarness.obfuscate(inJar, outJar, false, false, new TrimTransformer());
        ObfuscatorTestHarness.verifyJarBytecode(outJar);

        try (var jf = new JarFile(outJar.toFile())) {
            var entry = jf.getJarEntry("demo/SerBox.class");
            assertNotNull(entry);
            var cn = new ClassNode();
            new ClassReader(jf.getInputStream(entry).readAllBytes()).accept(cn, 0);
            var methodNames = cn.methods.stream().map(m -> m.name).toList();
            var fieldNames = cn.fields.stream().map(f -> f.name).toList();
            assertTrue(methodNames.contains("writeObject"), "writeObject must survive TrimTransformer");
            assertTrue(methodNames.contains("readObject"), "readObject must survive TrimTransformer");
            assertFalse(methodNames.contains("deadHelper"), "unused private helper should still be trimmed");
            assertTrue(fieldNames.contains("serialPersistentFields"), "serialPersistentFields must survive TrimTransformer");
        }
    }

    @Test
    void jpmsModuleAvoidsUnnamedRootPackageAndMultiReleaseRemaps(@TempDir Path tmp) throws Exception {
        Path inJar = tmp.resolve("jpms-mr-in.jar");
        Path outJar = tmp.resolve("jpms-mr-out.jar");

        var modCw = new ClassWriter(0);
        modCw.visit(V17, ACC_MODULE, "module-info", null, null, null);
        var mv = modCw.visitModule("demo.mod", 0, "1.0");
        mv.visitRequire("java.base", ACC_MANDATED, null);
        mv.visitEnd();
        modCw.visitEnd();

        var rootCw = new ClassWriter(ClassWriter.COMPUTE_MAXS | ClassWriter.COMPUTE_FRAMES);
        rootCw.visit(V17, ACC_PUBLIC, "demo/Helper", null, "java/lang/Object", null);
        var m = rootCw.visitMethod(ACC_PUBLIC | ACC_STATIC, "ping", "()I", null, null);
        m.visitCode();
        m.visitIntInsn(BIPUSH, 42);
        m.visitInsn(IRETURN);
        m.visitMaxs(1, 0);
        m.visitEnd();
        rootCw.visitEnd();

        var mrCw = new ClassWriter(ClassWriter.COMPUTE_MAXS | ClassWriter.COMPUTE_FRAMES);
        mrCw.visit(V17, ACC_PUBLIC, "demo/Helper", null, "java/lang/Object", null);
        var m2 = mrCw.visitMethod(ACC_PUBLIC | ACC_STATIC, "ping", "()I", null, null);
        m2.visitCode();
        m2.visitIntInsn(BIPUSH, 99);
        m2.visitInsn(IRETURN);
        m2.visitMaxs(1, 0);
        m2.visitEnd();
        mrCw.visitEnd();

        try (var jos = new JarOutputStream(new FileOutputStream(inJar.toFile()))) {
            jos.putNextEntry(new JarEntry("META-INF/MANIFEST.MF"));
            jos.write("Manifest-Version: 1.0\nMulti-Release: true\n".getBytes(StandardCharsets.UTF_8));
            jos.closeEntry();
            jos.putNextEntry(new JarEntry("module-info.class"));
            jos.write(modCw.toByteArray());
            jos.closeEntry();
            jos.putNextEntry(new JarEntry("demo/Helper.class"));
            jos.write(rootCw.toByteArray());
            jos.closeEntry();
            jos.putNextEntry(new JarEntry("META-INF/versions/21/demo/Helper.class"));
            jos.write(mrCw.toByteArray());
            jos.closeEntry();
        }

        Context.resetGlobalState();
        Context.newInstance()
                .computeFrames()
                .in(inJar.toString())
                .out(outJar.toString())
                .setSeed(1337L)
                .setVerifyOutput(true)
                .initialize()
                .transform(
                        new ClassSaltTransformer(),
                        new ClassRenameTransformer(),
                        new MethodRenameTransformer(),
                        new IntegerEncryptTransformer(),
                        new ControlFlowFlatteningTransformer(),
                        new MethodSaltTransformer(),
                        new FieldRenameTransformer()
                )
                .exportJar();

        try (var jf = new JarFile(outJar.toFile())) {
            var entries = jf.stream().map(JarEntry::getName).toList();
            for (var name : entries) {
                if (name.endsWith(".class") && !name.equals("module-info.class") && !name.startsWith("META-INF/")) {
                    assertTrue(name.contains("/"), "JPMS module class must not be in unnamed package: " + name);
                }
            }
            var mappedRoot = entries.stream()
                    .filter(n -> n.startsWith("kg/internal/") && n.endsWith(".class") && !n.contains("$"))
                    .toList();
            assertFalse(mappedRoot.isEmpty(), "Expected renamed classes under kg/internal/, entries=" + entries);
            boolean hasMatchingMr = mappedRoot.stream().anyMatch(r -> entries.contains("META-INF/versions/21/" + r));
            assertTrue(hasMatchingMr, "Multi-Release override must remap to match renamed root class, entries=" + entries);
        }
    }

    @Test
    void proguardRetracerHandlesJdk9FramesAndNativeMethod() {
        String map = """
                com.example.App -> a.b:
                    void run() -> x
                    void nativeCall() -> y
                """;
        var retracer = ProguardRetracer.parse(map);
        String trace = """
                Exception in thread "main" a.b: boom
                \tat app//a.b.x(Unknown Source)
                \tat demo.mod@1.0/a.b.y(Native Method)
                Suppressed: a.b: inner
                """;
        String out = retracer.retrace(trace);
        assertTrue(out.contains("Exception in thread \"main\" com.example.App: boom"), out);
        assertTrue(out.contains("at app//com.example.App.run(Unknown Source)"), out);
        assertTrue(out.contains("at demo.mod@1.0/com.example.App.nativeCall(Native Method)"), out);
        assertTrue(out.contains("Suppressed: com.example.App: inner"), out);
    }
}
