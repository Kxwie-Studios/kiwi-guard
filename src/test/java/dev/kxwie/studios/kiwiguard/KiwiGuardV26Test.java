package dev.kxwie.studios.kiwiguard;

import dev.kxwie.studios.kiwiguard.context.Context;
import dev.kxwie.studios.kiwiguard.exclude.Exclusions;
import dev.kxwie.studios.kiwiguard.file.mapping.ProguardMappingExport;
import dev.kxwie.studios.kiwiguard.file.mapping.ProguardRetracer;
import dev.kxwie.studios.kiwiguard.naming.Mapping;
import dev.kxwie.studios.kiwiguard.naming.Mappings;
import dev.kxwie.studios.kiwiguard.transform.impl.rename.ClassRenameTransformer;
import dev.kxwie.studios.kiwiguard.transform.impl.rename.MethodRenameTransformer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.objectweb.asm.ClassWriter;
import org.objectweb.asm.Label;
import org.objectweb.asm.Opcodes;

import java.io.File;
import java.io.FileOutputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.concurrent.Callable;
import java.util.concurrent.Executors;
import java.util.jar.JarEntry;
import java.util.jar.JarFile;
import java.util.jar.JarOutputStream;

import static org.junit.jupiter.api.Assertions.*;

class KiwiGuardV26Test implements Opcodes {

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
    void versionMatchesPomProjectVersion() throws Exception {
        String pom = Files.readString(Path.of("pom.xml"));
        String expected = pom.substring(pom.indexOf("<version>") + 9, pom.indexOf("</version>")).trim();
        assertEquals(expected, KiwiGuardInfo.rawVersion());
        assertEquals("v" + expected, KiwiGuardInfo.build());
    }

    @Test
    void frameworkGuardProtectsRelocatedKiwiNativeRtPackages(@TempDir Path tmp) throws Exception {
        Path inJar = tmp.resolve("kn-rt-in.jar");
        Path outJar = tmp.resolve("kn-rt-out.jar");

        var cw = new ClassWriter(ClassWriter.COMPUTE_MAXS | ClassWriter.COMPUTE_FRAMES);
        cw.visit(V17, ACC_PUBLIC, "dev/kxwie/studios/kiwinative/rt_a1b2c3d4/KiwiNativeLoader", null, "java/lang/Object", null);
        var m = cw.visitMethod(ACC_PUBLIC | ACC_STATIC, "load", "()V", null, null);
        m.visitCode();
        m.visitInsn(RETURN);
        m.visitMaxs(0, 0);
        m.visitEnd();
        cw.visitEnd();

        try (var jos = new JarOutputStream(new FileOutputStream(inJar.toFile()))) {
            jos.putNextEntry(new JarEntry("dev/kxwie/studios/kiwinative/rt_a1b2c3d4/KiwiNativeLoader.class"));
            jos.write(cw.toByteArray());
            jos.closeEntry();
        }

        ObfuscatorTestHarness.obfuscate(
                inJar,
                outJar,
                false,
                false,
                new ClassRenameTransformer(),
                new MethodRenameTransformer()
        );
        try (var jf = new JarFile(outJar.toFile())) {
            assertNotNull(
                    jf.getJarEntry("dev/kxwie/studios/kiwinative/rt_a1b2c3d4/KiwiNativeLoader.class"),
                    "Relocated Kiwi Native rt_* loader class must remain protected"
            );
        }
    }

    @Test
    void proguardLineRangesDisambiguateAggressiveOverloads(@TempDir Path tmp) throws Exception {
        Path inJar = tmp.resolve("ov-in.jar");
        Path outJar = tmp.resolve("ov-out.jar");
        Path mapFile = tmp.resolve("proguard.map");

        var cw = new ClassWriter(ClassWriter.COMPUTE_MAXS | ClassWriter.COMPUTE_FRAMES);
        cw.visit(V17, ACC_PUBLIC, "demo/Overloaded", null, "java/lang/Object", null);

        var m1 = cw.visitMethod(ACC_PUBLIC | ACC_STATIC, "alpha", "(I)I", null, null);
        m1.visitCode();
        Label l1 = new Label();
        m1.visitLabel(l1);
        m1.visitLineNumber(12, l1);
        m1.visitVarInsn(ILOAD, 0);
        Label l2 = new Label();
        m1.visitLabel(l2);
        m1.visitLineNumber(18, l2);
        m1.visitInsn(IRETURN);
        m1.visitMaxs(1, 1);
        m1.visitEnd();

        var m2 = cw.visitMethod(ACC_PUBLIC | ACC_STATIC, "beta", "(Ljava/lang/String;)I", null, null);
        m2.visitCode();
        Label l3 = new Label();
        m2.visitLabel(l3);
        m2.visitLineNumber(40, l3);
        m2.visitIntInsn(BIPUSH, 7);
        Label l4 = new Label();
        m2.visitLabel(l4);
        m2.visitLineNumber(48, l4);
        m2.visitInsn(IRETURN);
        m2.visitMaxs(1, 1);
        m2.visitEnd();
        cw.visitEnd();

        try (var jos = new JarOutputStream(new FileOutputStream(inJar.toFile()))) {
            jos.putNextEntry(new JarEntry("demo/Overloaded.class"));
            jos.write(cw.toByteArray());
            jos.closeEntry();
        }

        Context ctx = Context.newInstance()
                .computeFrames()
                .setAggressiveOverload(true)
                .setSeed(99L)
                .in(inJar.toString())
                .out(outJar.toString())
                .initialize()
                .transform(new ClassRenameTransformer(), new MethodRenameTransformer())
                .exportJar();
        new ProguardMappingExport(ctx, mapFile.toFile()).write();

        String mapText = Files.readString(mapFile);
        assertTrue(mapText.contains("12:18:int alpha(int) -> "), mapText);
        assertTrue(mapText.contains("40:48:int beta(java.lang.String) -> "), mapText);

        var retracer = ProguardRetracer.parse("""
                demo.Overloaded -> x.a:
                    12:18:int alpha(int) -> a
                    40:48:int beta(java.lang.String) -> a
                """);
        String out1 = retracer.retrace("\tat x.a.a(SourceFile:15)");
        String out2 = retracer.retrace("\tat x.a.a(SourceFile:44)");
        assertEquals("\tat demo.Overloaded.alpha(Overloaded.java:15)", out1);
        assertEquals("\tat demo.Overloaded.beta(Overloaded.java:44)", out2);
    }

    @Test
    void mappingsAndExclusionsAreThreadIsolated() throws Exception {
        var pool = Executors.newFixedThreadPool(2);
        try {
            Callable<Boolean> taskA = () -> {
                Context.resetGlobalState();
                Mappings.CLASS.register("a/Foo", new Mapping("a/Foo", "x/A"));
                Exclusions.RENAME_CLASS.addClass("a/Keep");
                Thread.sleep(40);
                return Mappings.CLASS.containsOld("a/Foo")
                        && !Mappings.CLASS.containsOld("b/Bar")
                        && Exclusions.RENAME_CLASS.classExclusions().size() == 1;
            };
            Callable<Boolean> taskB = () -> {
                Context.resetGlobalState();
                Mappings.CLASS.register("b/Bar", new Mapping("b/Bar", "y/B"));
                Thread.sleep(40);
                return Mappings.CLASS.containsOld("b/Bar")
                        && !Mappings.CLASS.containsOld("a/Foo")
                        && Exclusions.RENAME_CLASS.classExclusions().isEmpty();
            };
            var fa = pool.submit(taskA);
            var fb = pool.submit(taskB);
            assertTrue(fa.get());
            assertTrue(fb.get());
        } finally {
            pool.shutdownNow();
        }
    }
}
