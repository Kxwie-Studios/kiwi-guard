package dev.kxwie.studios.kiwiguard;

import com.google.gson.Gson;
import com.google.gson.JsonObject;
import dev.kxwie.studios.kiwiguard.context.Context;
import dev.kxwie.studios.kiwiguard.exclude.Exclusions;
import dev.kxwie.studios.kiwiguard.file.mapping.ProguardRetracer;
import dev.kxwie.studios.kiwiguard.transform.Setting;
import dev.kxwie.studios.kiwiguard.transform.Transformer;
import dev.kxwie.studios.kiwiguard.transform.TransformerOrder;
import dev.kxwie.studios.kiwiguard.transform.impl.data.ints.IntegerEncryptTransformer;
import dev.kxwie.studios.kiwiguard.transform.impl.data.strings.StringEncryptTransformer;
import dev.kxwie.studios.kiwiguard.transform.impl.rename.ClassRenameTransformer;
import dev.kxwie.studios.kiwiguard.transform.impl.rename.MethodParameterObfuscationTransformer;
import dev.kxwie.studios.kiwiguard.transform.impl.salt.ClassSaltTransformer;
import dev.kxwie.studios.kiwiguard.transform.impl.salt.MethodSaltTransformer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.objectweb.asm.ClassReader;
import org.objectweb.asm.tree.ClassNode;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

class KiwiGuardV24Test {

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
    void quiltModJsonRemapsEntrypoints() throws Exception {
        var sources = Map.of("v24.quilt.DemoQuiltMod", """
                package v24.quilt;
                public class DemoQuiltMod {
                    public void onInitialize() {}
                }
                """);
        var quiltJson = """
                {
                  "schema_version": 1,
                  "quilt_loader": {
                    "id": "demo_quilt",
                    "entrypoints": {
                      "init": ["v24.quilt.DemoQuiltMod", {"adapter": "default", "value": "v24.quilt.DemoQuiltMod::onInitialize"}]
                    }
                  }
                }
                """;
        var resources = Map.of("quilt.mod.json", quiltJson.getBytes(StandardCharsets.UTF_8));
        Path inJar = ObfuscatorTestHarness.compileToJar(tempDir, "in_quilt.jar", sources, resources);
        Path outJar = tempDir.resolve("out_quilt.jar");

        ObfuscatorTestHarness.obfuscate(inJar, outJar, false, true, new ClassRenameTransformer());
        var entries = ObfuscatorTestHarness.readJarEntries(outJar);
        var remappedJson = new Gson().fromJson(new String(entries.get("quilt.mod.json"), StandardCharsets.UTF_8), JsonObject.class);
        var initArr = remappedJson.getAsJsonObject("quilt_loader").getAsJsonObject("entrypoints").getAsJsonArray("init");
        var first = initArr.get(0).getAsString();
        var second = initArr.get(1).getAsJsonObject().get("value").getAsString();
        assertNotEquals("v24.quilt.DemoQuiltMod", first);
        assertTrue(entries.containsKey(first.replace('.', '/') + ".class"));
        assertEquals(first + "::onInitialize", second);
    }

    @Test
    void parameterAnnotationsSurviveSaltingAndParamObfuscation() throws Exception {
        var sources = new LinkedHashMap<String, String>();
        sources.put("v24.Tag", """
                package v24;
                import java.lang.annotation.*;
                @Retention(RetentionPolicy.RUNTIME)
                @Target(ElementType.PARAMETER)
                public @interface Tag { String value(); }
                """);
        sources.put("v24.AnnotatedService", """
                package v24;
                public class AnnotatedService {
                    private static int compute(@Tag("lhs") int a, @Tag("rhs") int b) {
                        return a * 10 + b;
                    }
                    public static String run() throws Exception {
                        int val = compute(4, 2);
                        for (var m : AnnotatedService.class.getDeclaredMethods()) {
                            if (m.getName().equals("compute")) {
                                var anns = m.getParameterAnnotations();
                                return val + ":" + ((Tag) anns[0][0]).value() + ":" + ((Tag) anns[1][0]).value();
                            }
                        }
                        return "missing";
                    }
                }
                """);

        Path inJar = ObfuscatorTestHarness.compileToJar(tempDir, "in_ann.jar", sources, Map.of());
        assertEquals("42:lhs:rhs", ObfuscatorTestHarness.invokeStatic(inJar, "v24.AnnotatedService", "run"));

        Path outJar = tempDir.resolve("out_ann.jar");
        Context.resetGlobalState();
        Exclusions.METHOD_SALTING.addMethod("v24/AnnotatedService.run()Ljava/lang/String;");
        Exclusions.PARAMETER_OBFUSCATE.addMethod("v24/AnnotatedService.run()Ljava/lang/String;");

        Context.newInstance()
                .computeFrames()
                .in(inJar.toString())
                .out(outJar.toString())
                .initialize()
                .transform(new MethodSaltTransformer(), new MethodParameterObfuscationTransformer())
                .exportJar();

        ObfuscatorTestHarness.verifyJarBytecode(outJar);
        assertEquals("42:lhs:rhs", ObfuscatorTestHarness.invokeStatic(outJar, "v24.AnnotatedService", "run"));
    }

    @Test
    void diamondInterfaceSaltingAndExcludedPackagePrivatePeersWork() throws Exception {
        var sources = new LinkedHashMap<String, String>();
        sources.put("v24.pkg.BaseI", "package v24.pkg; public interface BaseI { int calc(int x); }");
        sources.put("v24.pkg.LeftI", "package v24.pkg; public interface LeftI extends BaseI { int calc(int x); }");
        sources.put("v24.pkg.RightI", "package v24.pkg; public interface RightI extends BaseI { int calc(int x); }");
        sources.put("v24.pkg.DiamondImpl", """
                package v24.pkg;
                public class DiamondImpl implements LeftI, RightI {
                    @Override public int calc(int x) { return PeerHelper.offset() + x * 3; }
                }
                """);
        sources.put("v24.pkg.PeerHelper", """
                package v24.pkg;
                class PeerHelper {
                    static int offset() { return 12; }
                }
                """);
        sources.put("v24.pkg.Entry", """
                package v24.pkg;
                public class Entry {
                    public static int run() {
                        LeftI l = new DiamondImpl();
                        RightI r = new DiamondImpl();
                        return l.calc(5) + r.calc(7);
                    }
                }
                """);

        Path inJar = ObfuscatorTestHarness.compileToJar(tempDir, "in_diamond.jar", sources, Map.of());
        int baseline = (int) ObfuscatorTestHarness.invokeStatic(inJar, "v24.pkg.Entry", "run");
        assertEquals(60, baseline);

        Path outJar = tempDir.resolve("out_diamond.jar");
        Context.resetGlobalState();
        Exclusions.RENAME_CLASS.addClass("v24/pkg/Entry");
        Exclusions.RENAME_CLASS.addClass("v24/pkg/PeerHelper");
        Exclusions.RENAME_METHOD.addMethod("v24/pkg/Entry.run()I");
        Exclusions.METHOD_SALTING.addMethod("v24/pkg/Entry.run()I");
        Exclusions.PARAMETER_OBFUSCATE.addMethod("v24/pkg/Entry.run()I");

        Context.newInstance()
                .computeFrames()
                .in(inJar.toString())
                .out(outJar.toString())
                .initialize()
                .transform(new ClassRenameTransformer(), new MethodSaltTransformer())
                .exportJar();

        ObfuscatorTestHarness.verifyJarBytecode(outJar);
        assertEquals(baseline, ObfuscatorTestHarness.invokeStatic(outJar, "v24.pkg.Entry", "run"));
    }

    @Test
    void integerEncryptIsDeterministicWithSeedAndNativeClassIsProtected() throws Exception {
        var sources = new LinkedHashMap<String, String>();
        sources.put("v24.SeedCalc", """
                package v24;
                public class SeedCalc {
                    public static int calc(int x) { return (x ^ 0x5A3C12) + 987654; }
                }
                """);
        sources.put("v24.NativeBridge", """
                package v24;
                public class NativeBridge {
                    public static native int nativeAdd(int a, int b);
                }
                """);

        Path inJar = ObfuscatorTestHarness.compileToJar(tempDir, "in_seed.jar", sources, Map.of());
        Path outA = tempDir.resolve("out_seed_a.jar");
        Path outB = tempDir.resolve("out_seed_b.jar");

        for (var out : new Path[]{outA, outB}) {
            Context.resetGlobalState();
            Context.newInstance()
                    .computeFrames()
                    .setSeed(99112233L)
                    .in(inJar.toString())
                    .out(out.toString())
                    .initialize()
                    .transform(new ClassRenameTransformer(), new ClassSaltTransformer(), new IntegerEncryptTransformer())
                    .exportJar();
        }

        var entriesA = ObfuscatorTestHarness.readJarEntries(outA);
        var entriesB = ObfuscatorTestHarness.readJarEntries(outB);
        assertEquals(entriesA.keySet(), entriesB.keySet());
        for (var key : entriesA.keySet()) {
            assertArrayEquals(entriesA.get(key), entriesB.get(key), "Mismatch on entry " + key);
        }
        assertTrue(entriesA.containsKey("v24/NativeBridge.class"), "Class with native method must not be renamed");
    }

    @Test
    @SuppressWarnings("unchecked")
    void condyOmitsUnusedCacheFieldAndRetraceRestoresStackTrace() throws Exception {
        var sources = Map.of("v24.CondyNoCache", """
                package v24;
                public class CondyNoCache {
                    public static String greet() { return "kiwi-guard-v24-salted-condy"; }
                }
                """);
        Path inJar = ObfuscatorTestHarness.compileToJar(tempDir, "in_cnc.jar", sources, Map.of());
        Path outJar = tempDir.resolve("out_cnc.jar");
        var strPass = new StringEncryptTransformer();
        for (var s : strPass.settings()) {
            if (s.key().equals("mode")) ((Setting<String>) s).setValue("condy");
        }
        ObfuscatorTestHarness.obfuscate(inJar, outJar, false, false, new ClassSaltTransformer(), strPass);
        ObfuscatorTestHarness.verifyJarBytecode(outJar);
        assertEquals("kiwi-guard-v24-salted-condy", ObfuscatorTestHarness.invokeStatic(outJar, "v24.CondyNoCache", "greet"));

        var cn = new ClassNode();
        new ClassReader(ObfuscatorTestHarness.readJarEntries(outJar).get("v24/CondyNoCache.class")).accept(cn, 0);
        boolean hasObjCache = cn.fields.stream().anyMatch(f -> "[Ljava/lang/Object;".equals(f.desc));
        assertFalse(hasObjCache, "CondyStringDecryptor should not emit an unused [Ljava/lang/Object; cache field");

        var mapText = """
                com.example.App -> a.b:
                    void crashNow(int) -> c
                """;
        var trace = """
                java.lang.IllegalStateException: boom
                \tat a.b.c(b.java:42)
                """;
        var retraced = ProguardRetracer.parse(mapText).retrace(trace);
        assertTrue(retraced.contains("at com.example.App.crashNow(App.java:42)"));

        Path mapFile = tempDir.resolve("custom.map");
        Path traceFile = tempDir.resolve("trace.txt");
        Files.writeString(mapFile, mapText);
        Files.writeString(traceFile, trace);
        assertEquals(0, Main.run(new String[]{"--retrace=" + mapFile, "--trace=" + traceFile}));
    }
}
