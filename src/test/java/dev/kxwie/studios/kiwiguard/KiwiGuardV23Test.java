package dev.kxwie.studios.kiwiguard;

import com.google.gson.Gson;
import com.google.gson.JsonObject;
import dev.kxwie.studios.kiwiguard.context.Context;
import dev.kxwie.studios.kiwiguard.exclude.Exclusions;
import dev.kxwie.studios.kiwiguard.file.impl.exclusions.ExclusionLoader;
import dev.kxwie.studios.kiwiguard.transform.Setting;
import dev.kxwie.studios.kiwiguard.transform.Transformer;
import dev.kxwie.studios.kiwiguard.transform.TransformerOrder;
import dev.kxwie.studios.kiwiguard.transform.impl.data.strings.StringEncryptTransformer;
import dev.kxwie.studios.kiwiguard.transform.impl.flow.SwitchObfuscationTransformer;
import dev.kxwie.studios.kiwiguard.transform.impl.optimize.TrimTransformer;
import dev.kxwie.studios.kiwiguard.transform.impl.rename.ClassRenameTransformer;
import dev.kxwie.studios.kiwiguard.transform.impl.rename.FieldRenameTransformer;
import dev.kxwie.studios.kiwiguard.transform.impl.rename.MethodParameterObfuscationTransformer;
import dev.kxwie.studios.kiwiguard.transform.impl.rename.MethodRenameTransformer;
import dev.kxwie.studios.kiwiguard.transform.impl.salt.ClassSaltTransformer;
import dev.kxwie.studios.kiwiguard.transform.impl.salt.MethodSaltTransformer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.objectweb.asm.ClassReader;
import org.objectweb.asm.ClassWriter;
import org.objectweb.asm.ConstantDynamic;
import org.objectweb.asm.Opcodes;
import org.objectweb.asm.tree.ClassNode;
import org.objectweb.asm.tree.InvokeDynamicInsnNode;
import org.objectweb.asm.tree.LdcInsnNode;
import org.objectweb.asm.tree.LookupSwitchInsnNode;
import org.objectweb.asm.tree.TableSwitchInsnNode;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

class KiwiGuardV23Test {

    @TempDir
    Path tempDir;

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
    @SuppressWarnings("unchecked")
    void condyStringsDecryptAndHidePlaintext() throws Exception {
        var sources = Map.of("v23.CondyTarget", """
                package v23;
                public class CondyTarget {
                    public static String run() {
                        String a = "condy-secret-alpha";
                        String b = "condy-unicode-Österreich-日本語";
                        String c = "";
                        return a + "|" + b + "|" + c.length() + "|" + (a == "condy-secret-alpha");
                    }
                }
                """);

        Path inJar = ObfuscatorTestHarness.compileToJar(tempDir, "in_condy.jar", sources, Map.of());
        String baseline = (String) ObfuscatorTestHarness.invokeStatic(inJar, "v23.CondyTarget", "run");

        Path outJar = tempDir.resolve("out_condy.jar");
        var strPass = new StringEncryptTransformer();
        for (var s : strPass.settings()) {
            if (s.key().equals("mode")) ((Setting<String>) s).setValue("condy");
            if (s.key().equals("minLength")) ((Setting<Integer>) s).setValue(0);
        }

        ObfuscatorTestHarness.obfuscate(inJar, outJar, false, false, new ClassSaltTransformer(), strPass);
        ObfuscatorTestHarness.verifyJarBytecode(outJar);

        var entries = ObfuscatorTestHarness.readJarEntries(outJar);
        var bytes = entries.get("v23/CondyTarget.class");
        assertNotNull(bytes);
        var rawText = new String(bytes, StandardCharsets.ISO_8859_1);
        assertFalse(rawText.contains("condy-secret-alpha"), "Plaintext string must not remain in bytecode");

        var cn = new ClassNode();
        new ClassReader(bytes).accept(cn, 0);
        boolean hasCondy = false;
        for (var m : cn.methods) {
            for (var insn : m.instructions) {
                if (insn instanceof LdcInsnNode ldc && ldc.cst instanceof ConstantDynamic) {
                    hasCondy = true;
                }
            }
        }
        assertTrue(hasCondy, "Expected ConstantDynamic LDC in condy mode");
        assertEquals(baseline, ObfuscatorTestHarness.invokeStatic(outJar, "v23.CondyTarget", "run"));
    }

    @Test
    void switchBijectionPreservesAllCasesAndDefault() throws Exception {
        var sources = Map.of("v23.SwitchStress", """
                package v23;
                public class SwitchStress {
                    private static int dense(int x) {
                        return switch (x) {
                            case 0 -> 101;
                            case 1 -> 202;
                            case 2 -> 303;
                            case 3 -> 404;
                            case 4 -> 505;
                            default -> x * 7 + 9;
                        };
                    }

                    private static int sparse(int x) {
                        return switch (x) {
                            case -1000 -> 11;
                            case 7 -> 22;
                            case 99999 -> 33;
                            case Integer.MIN_VALUE -> 44;
                            default -> -x ^ 0x55;
                        };
                    }

                    public static long check() {
                        long acc = 0;
                        int[] probe = {-1000, -5, -1, 0, 1, 2, 3, 4, 5, 7, 42, 99999, Integer.MIN_VALUE, Integer.MAX_VALUE};
                        for (int p : probe) {
                            acc = acc * 31L + dense(p) + sparse(p);
                        }
                        return acc;
                    }
                }
                """);

        Path inJar = ObfuscatorTestHarness.compileToJar(tempDir, "in_sw.jar", sources, Map.of());
        long baseline = (long) ObfuscatorTestHarness.invokeStatic(inJar, "v23.SwitchStress", "check");

        Path outJar = tempDir.resolve("out_sw.jar");
        var swPass = new SwitchObfuscationTransformer();
        ObfuscatorTestHarness.obfuscate(inJar, outJar, false, false, new ClassSaltTransformer(), swPass);
        ObfuscatorTestHarness.verifyJarBytecode(outJar);
        assertTrue(swPass.changes() > 0);

        var entries = ObfuscatorTestHarness.readJarEntries(outJar);
        var cn = new ClassNode();
        new ClassReader(entries.get("v23/SwitchStress.class")).accept(cn, 0);
        int tableCount = 0;
        int lookupCount = 0;
        for (var m : cn.methods) {
            for (var insn : m.instructions) {
                if (insn instanceof TableSwitchInsnNode) tableCount++;
                if (insn instanceof LookupSwitchInsnNode) lookupCount++;
            }
        }
        assertEquals(0, tableCount, "TABLESWITCH should be rewritten to salted LOOKUPSWITCH");
        assertTrue(lookupCount >= 2, "Expected obfuscated LOOKUPSWITCH instructions");
        assertEquals(baseline, ObfuscatorTestHarness.invokeStatic(outJar, "v23.SwitchStress", "check"));
    }

    @Test
    void sealedHierarchyModuleInfoAndMultiReleaseSurviveFullPipeline() throws Exception {
        var sources = new LinkedHashMap<String, String>();
        sources.put("v23.sealedpkg.Shape", """
                package v23.sealedpkg;
                public sealed interface Shape permits Circle, Square {
                    int area();
                }
                """);
        sources.put("v23.sealedpkg.Circle", """
                package v23.sealedpkg;
                public final class Circle implements Shape {
                    private final int r;
                    public Circle(int r) { this.r = r; }
                    @Override public int area() { return r * r * 3; }
                }
                """);
        sources.put("v23.sealedpkg.Square", """
                package v23.sealedpkg;
                public final class Square implements Shape {
                    private final int s;
                    public Square(int s) { this.s = s; }
                    @Override public int area() { return s * s; }
                }
                """);
        sources.put("v23.sealedpkg.Runner", """
                package v23.sealedpkg;
                public class Runner {
                    public static int run() {
                        Shape a = new Circle(4);
                        Shape b = new Square(5);
                        return a.area() + b.area();
                    }
                }
                """);

        var cw = new ClassWriter(0);
        cw.visit(Opcodes.V9, Opcodes.ACC_MODULE, "module-info", null, null, null);
        var mv = cw.visitModule("demo.mod", 0, "1.0");
        mv.visitRequire("java.base", Opcodes.ACC_MANDATED, null);
        mv.visitEnd();
        cw.visitEnd();

        var resources = new LinkedHashMap<String, byte[]>();
        resources.put("module-info.class", cw.toByteArray());
        resources.put("META-INF/versions/21/v23/sealedpkg/Extra.class", new byte[]{(byte) 0xCA, (byte) 0xFE, (byte) 0xBA, (byte) 0xBE});

        Path inJar = ObfuscatorTestHarness.compileToJar(tempDir, "in_sealed.jar", sources, resources);
        int baseline = (int) ObfuscatorTestHarness.invokeStatic(inJar, "v23.sealedpkg.Runner", "run");
        assertEquals(73, baseline);

        Path outJar = tempDir.resolve("out_sealed.jar");
        Context.resetGlobalState();
        Exclusions.TRIM.addMethod("v23/sealedpkg/Runner.run()I");
        Exclusions.RENAME_CLASS.addClass("v23/sealedpkg/Shape");
        Exclusions.RENAME_CLASS.addClass("v23/sealedpkg/Runner");
        Exclusions.RENAME_METHOD.addMethod("v23/sealedpkg/Runner.run()I");
        Exclusions.METHOD_SALTING.addMethod("v23/sealedpkg/Runner.run()I");
        Exclusions.PARAMETER_OBFUSCATE.addMethod("v23/sealedpkg/Runner.run()I");

        Context.newInstance()
                .computeFrames()
                .in(inJar.toString())
                .out(outJar.toString())
                .initialize()
                .transform(TransformerOrder.createTransformers().toArray(new Transformer[0]))
                .exportJar();

        var entries = ObfuscatorTestHarness.readJarEntries(outJar);
        assertTrue(entries.containsKey("module-info.class"), "module-info.class must not be trimmed or renamed");
        assertArrayEquals(
                new byte[]{(byte) 0xCA, (byte) 0xFE, (byte) 0xBA, (byte) 0xBE},
                entries.get("META-INF/versions/21/v23/sealedpkg/Extra.class"),
                "Multi-Release entry must be passed through verbatim"
        );
        assertEquals(baseline, ObfuscatorTestHarness.invokeStatic(outJar, "v23.sealedpkg.Runner", "run"));
    }

    @Test
    void serializationHooksAndRecordsSurviveSaltingAndParamObfuscation() throws Exception {
        var sources = new LinkedHashMap<String, String>();
        sources.put("v23.CustomSer", """
                package v23;
                import java.io.*;
                public class CustomSer implements Serializable {
                    private static final long serialVersionUID = 99L;
                    private transient int secret;
                    public CustomSer(int s) { this.secret = s; }
                    private void writeObject(ObjectOutputStream out) throws IOException {
                        out.defaultWriteObject();
                        out.writeInt(secret ^ 0x1234);
                    }
                    private void readObject(ObjectInputStream in) throws IOException, ClassNotFoundException {
                        in.defaultReadObject();
                        this.secret = in.readInt() ^ 0x1234;
                    }
                    public int secret() { return secret; }
                }
                """);
        sources.put("v23.PointRec", """
                package v23;
                public record PointRec(int x, int y) {
                    public int sum() { return x + y; }
                }
                """);
        sources.put("v23.SerRunner", """
                package v23;
                import java.io.*;
                public class SerRunner {
                    public static int run() throws Exception {
                        var orig = new CustomSer(777);
                        var baos = new ByteArrayOutputStream();
                        try (var oos = new ObjectOutputStream(baos)) {
                            oos.writeObject(orig);
                        }
                        CustomSer restored;
                        try (var ois = new ObjectInputStream(new ByteArrayInputStream(baos.toByteArray()))) {
                            restored = (CustomSer) ois.readObject();
                        }
                        var pt = new PointRec(15, 27);
                        return restored.secret() + pt.x() + pt.y() + pt.sum();
                    }
                }
                """);

        Path inJar = ObfuscatorTestHarness.compileToJar(tempDir, "in_ser.jar", sources, Map.of());
        int baseline = (int) ObfuscatorTestHarness.invokeStatic(inJar, "v23.SerRunner", "run");
        assertEquals(777 + 15 + 27 + 42, baseline);

        Path outJar = tempDir.resolve("out_ser.jar");
        Context.resetGlobalState();
        Exclusions.RENAME_METHOD.addMethod("v23/SerRunner.run()I");
        Exclusions.METHOD_SALTING.addMethod("v23/SerRunner.run()I");
        Exclusions.PARAMETER_OBFUSCATE.addMethod("v23/SerRunner.run()I");

        Context.newInstance()
                .computeFrames()
                .in(inJar.toString())
                .out(outJar.toString())
                .initialize()
                .transform(
                        new FieldRenameTransformer(),
                        new MethodRenameTransformer(),
                        new MethodSaltTransformer(),
                        new ClassSaltTransformer(),
                        new MethodParameterObfuscationTransformer()
                )
                .exportJar();

        ObfuscatorTestHarness.verifyJarBytecode(outJar);
        assertEquals(baseline, ObfuscatorTestHarness.invokeStatic(outJar, "v23.SerRunner", "run"));
    }

    @Test
    void siblingMethodRenameAvoidsCollisions() throws Exception {
        var sources = new LinkedHashMap<String, String>();
        sources.put("v23.Worker", "package v23; public interface Worker { int work(); }");
        sources.put("v23.ImplA", """
                package v23;
                public class ImplA implements Worker {
                    public int b() { return 10; }
                    @Override public int work() { return b() + 1; }
                }
                """);
        sources.put("v23.ImplB", """
                package v23;
                public class ImplB implements Worker {
                    public int a() { return 20; }
                    @Override public int work() { return a() + 2; }
                }
                """);
        sources.put("v23.SiblingEntry", """
                package v23;
                public class SiblingEntry {
                    public static int run() {
                        Worker w1 = new ImplA();
                        Worker w2 = new ImplB();
                        return w1.work() + w2.work();
                    }
                }
                """);

        Path inJar = ObfuscatorTestHarness.compileToJar(tempDir, "in_sib.jar", sources, Map.of());
        Path outJar = tempDir.resolve("out_sib.jar");

        Context.resetGlobalState();
        Exclusions.RENAME_METHOD.addMethod("v23/SiblingEntry.run()I");
        Context.newInstance()
                .computeFrames()
                .setDictionary("abc")
                .setAggressiveOverload(true)
                .in(inJar.toString())
                .out(outJar.toString())
                .initialize()
                .transform(new MethodRenameTransformer())
                .exportJar();

        ObfuscatorTestHarness.verifyJarBytecode(outJar);
        assertEquals(33, ObfuscatorTestHarness.invokeStatic(outJar, "v23.SiblingEntry", "run"));
    }

    @Test
    void initExclusionsSchemaIsValidAndStrongPresetAutoTargetsInternalRefs() throws Exception {
        Path ws = Files.createDirectories(tempDir.resolve("ws_v23"));
        Context.setWorkspaceDir(ws.toFile());

        assertEquals(0, Main.run(new String[]{"--init"}));
        var exclJson = new Gson().fromJson(Files.readString(ws.resolve("exclusions.json")), JsonObject.class);
        assertTrue(exclJson.get("global").isJsonObject(), "exclusions.json global entry must be an object");
        assertDoesNotThrow(() -> new ExclusionLoader("exclusions.json").load());

        var sources = new LinkedHashMap<String, String>();
        sources.put("v23.CalcHelper", """
                package v23;
                public class CalcHelper {
                    public int factor = 7;
                    public int mul(int x) { return x * factor; }
                }
                """);
        sources.put("v23.StrongApp", """
                package v23;
                public class StrongApp {
                    public static int mainCalc(int n) {
                        var h = new CalcHelper();
                        return h.mul(n) + h.factor;
                    }
                }
                """);
        var resources = Map.of(
                "META-INF/MANIFEST.MF",
                "Manifest-Version: 1.0\r\nMain-Class: v23.StrongApp\r\n\r\n".getBytes(StandardCharsets.UTF_8)
        );

        Path inJar = ObfuscatorTestHarness.compileToJar(tempDir, "in_strong.jar", sources, resources);
        Path outJar = tempDir.resolve("out_strong.jar");

        assertEquals(0, Main.run(new String[]{
                "--in=" + inJar,
                "--out=" + outJar,
                "--preset=strong",
                "--seed=232323",
                "--verify",
                "--skipUpdateCheck"
        }));

        var entries = ObfuscatorTestHarness.readJarEntries(outJar);
        boolean foundRefIndy = false;
        for (var e : entries.entrySet()) {
            if (!e.getKey().endsWith(".class")) continue;
            var cn = new ClassNode();
            new ClassReader(e.getValue()).accept(cn, 0);
            for (var m : cn.methods) {
                for (var insn : m.instructions) {
                    if (insn instanceof InvokeDynamicInsnNode indy
                            && !"java/lang/invoke/LambdaMetafactory".equals(indy.bsm.getOwner())
                            && !"java/lang/invoke/StringConcatFactory".equals(indy.bsm.getOwner())) {
                        foundRefIndy = true;
                    }
                }
            }
        }
        assertTrue(foundRefIndy, "Strong preset should automatically obfuscate internal references via invokedynamic");
    }

    @Test
    void quiltNeoForgeMixinsInnerClassesAndAgentPremainProtected() throws Exception {
        var sources = new LinkedHashMap<String, String>();
        sources.put("org.spongepowered.asm.mixin.Mixin", """
                package org.spongepowered.asm.mixin;
                import java.lang.annotation.*;
                @Retention(RetentionPolicy.CLASS)
                @Target(ElementType.TYPE)
                public @interface Mixin { Class<?>[] value() default {}; }
                """);
        sources.put("v23.mod.NestedMixin", """
                package v23.mod;
                import org.spongepowered.asm.mixin.Mixin;
                @Mixin(Object.class)
                public class NestedMixin {
                    public static class Inner {
                        public int v() { return 5 + 7; }
                    }
                }
                """);
        sources.put("v23.agent.MyAgent", """
                package v23.agent;
                public class MyAgent {
                    public static void premain(String args) {}
                }
                """);

        var resources = new LinkedHashMap<String, byte[]>();
        resources.put("META-INF/MANIFEST.MF",
                "Manifest-Version: 1.0\r\nPremain-Class: v23.agent.MyAgent\r\n\r\n".getBytes(StandardCharsets.UTF_8));
        resources.put("META-INF/neoforge.mods.toml", """
                [[mixins]]
                config = "nf.mixins.json"
                """.getBytes(StandardCharsets.UTF_8));
        resources.put("nf.mixins.json", """
                {"package": "v23.mod", "mixins": ["NestedMixin"]}
                """.getBytes(StandardCharsets.UTF_8));

        Path inJar = ObfuscatorTestHarness.compileToJar(tempDir, "in_fw.jar", sources, resources);
        Path outJar = tempDir.resolve("out_fw.jar");

        ObfuscatorTestHarness.obfuscate(
                inJar,
                outJar,
                true,
                true,
                TransformerOrder.createTransformers().toArray(new Transformer[0])
        );
        ObfuscatorTestHarness.verifyJarBytecode(outJar);

        var entries = ObfuscatorTestHarness.readJarEntries(outJar);
        assertTrue(entries.containsKey("v23/mod/NestedMixin.class"));
        assertTrue(entries.containsKey("v23/mod/NestedMixin$Inner.class"), "@Mixin inner class must stay intact");

        boolean foundPremain = false;
        for (var e : entries.entrySet()) {
            if (!e.getKey().endsWith(".class")) continue;
            var cn = new ClassNode();
            new ClassReader(e.getValue()).accept(cn, 0);
            for (var m : cn.methods) {
                if ("premain".equals(m.name) && "(Ljava/lang/String;)V".equals(m.desc)) {
                    foundPremain = true;
                }
            }
        }
        assertTrue(foundPremain, "Java agent premain signature must be protected");
    }
}
