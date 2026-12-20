package dev.kxwie.studios.kxwieguard;

import com.google.gson.Gson;
import com.google.gson.JsonObject;
import dev.kxwie.studios.kxwieguard.analysis.verify.BytecodeVerifier;
import dev.kxwie.studios.kxwieguard.context.Context;
import dev.kxwie.studios.kxwieguard.exclude.Exclusions;
import dev.kxwie.studios.kxwieguard.transform.Setting;
import dev.kxwie.studios.kxwieguard.transform.Transformer;
import dev.kxwie.studios.kxwieguard.transform.TransformerOrder;
import dev.kxwie.studios.kxwieguard.transform.impl.data.ConstantsFixTransformer;
import dev.kxwie.studios.kxwieguard.transform.impl.data.NumberObfuscationTransformer;
import dev.kxwie.studios.kxwieguard.transform.impl.data.ints.IntegerEncryptTransformer;
import dev.kxwie.studios.kxwieguard.transform.impl.data.strings.StringEncryptTransformer;
import dev.kxwie.studios.kxwieguard.transform.impl.dynamic.ReferenceObfuscationTransformer;
import dev.kxwie.studios.kxwieguard.transform.impl.flow.BogusJumpTransformer;
import dev.kxwie.studios.kxwieguard.transform.impl.flow.ControlFlowFlatteningTransformer;
import dev.kxwie.studios.kxwieguard.transform.impl.flow.ControlFlowShufflingTransformer;
import dev.kxwie.studios.kxwieguard.transform.impl.flow.ExceptionFlowTransformer;
import dev.kxwie.studios.kxwieguard.transform.impl.optimize.DeadCodeCleanTransformer;
import dev.kxwie.studios.kxwieguard.transform.impl.optimize.TrimTransformer;
import dev.kxwie.studios.kxwieguard.transform.impl.rename.ClassRenameTransformer;
import dev.kxwie.studios.kxwieguard.transform.impl.rename.FieldRenameTransformer;
import dev.kxwie.studios.kxwieguard.transform.impl.rename.MethodParameterObfuscationTransformer;
import dev.kxwie.studios.kxwieguard.transform.impl.rename.MethodRenameTransformer;
import dev.kxwie.studios.kxwieguard.transform.impl.salt.ClassSaltTransformer;
import dev.kxwie.studios.kxwieguard.transform.impl.salt.MethodSaltTransformer;
import dev.kxwie.studios.kxwieguard.transform.impl.strip.LineNumberTransformer;
import dev.kxwie.studios.kxwieguard.transform.impl.strip.LocalVariableNameTransformer;
import dev.kxwie.studios.kxwieguard.transform.impl.strip.MetadataStripTransformer;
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
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.jar.JarEntry;
import java.util.jar.JarInputStream;
import java.util.jar.JarOutputStream;

import static org.junit.jupiter.api.Assertions.*;

class TransformerExecutionTest {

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

    private static Map<String, String> fixtureSources() {
        var sources = new LinkedHashMap<String, String>();

        sources.put("fixture.Marker", """
                package fixture;
                public interface Marker {}
                """);

        sources.put("fixture.MyAction", """
                package fixture;
                public interface MyAction {
                    void run();
                }
                """);

        sources.put("fixture.IntOp", """
                package fixture;
                public interface IntOp {
                    int apply(int x);
                }
                """);

        sources.put("fixture.UserRecord", """
                package fixture;
                public record UserRecord(String name, int score) {}
                """);

        sources.put("fixture.Mode", """
                package fixture;
                public enum Mode {
                    FAST(10), SLOW(1);
                    private final int factor;
                    Mode(int factor) { this.factor = factor; }
                    public int scale(int v) { return v * factor; }
                }
                """);

        sources.put("fixture.BaseHelper", """
                package fixture;
                public class BaseHelper implements Marker {
                    public static int staticAdd(int a, int b) {
                        return a + b;
                    }
                    public int compute(int x) {
                        return x * 2;
                    }
                }
                """);

        sources.put("fixture.SubHelper", """
                package fixture;
                public class SubHelper extends BaseHelper implements MyAction, Runnable {
                    private int state;
                    public SubHelper(int seed) {
                        super();
                        if (seed > 0) {
                            this.state = seed + 5;
                        } else {
                            this.state = 1;
                        }
                    }
                    @Override
                    public void run() {
                        this.state += 3;
                    }
                    @Override
                    public int compute(int x) {
                        return super.compute(x) + state;
                    }
                    public int state() {
                        return state;
                    }
                    private int unusedDeadHelper() {
                        return 9999;
                    }
                }
                """);

        sources.put("fixture.Entry", """
                package fixture;
                import java.lang.invoke.MethodHandles;
                import java.lang.invoke.MethodType;
                import java.util.ArrayList;
                import java.util.LinkedList;
                import java.util.List;

                public class Entry {
                    public static final int CONST_INT = 1337;
                    public static final String CONST_STR = "KxwieGuard-Const";
                    private static final long serialVersionUID = 42L;
                    private static int staticCounter = 100;

                    private static int secretCalc(int a, int b) {
                        int acc = 0;
                        for (int i = 0; i < a; i++) {
                            switch (i % 4) {
                                case 0 -> acc += b + 11;
                                case 1 -> acc += b * 2;
                                case 2 -> acc -= 3;
                                default -> acc ^= (i + 7);
                            }
                        }
                        return acc;
                    }

                    private static String formatArraysAndTypes(int[] ints, String[] strs, long l, double d) {
                        return "ints=" + ints.length + ",ref=" + (ints != null) + ",arr=" + ("" + ints).startsWith("[I@")
                                + ",sarr=" + ("" + strs).startsWith("[Ljava.lang.String;@")
                                + ",l=" + l + ",d=" + d + ",empty=" + "" + ",c=" + CONST_STR;
                    }

                    private static int tryCatchFlow(int x) {
                        int r = 0;
                        try {
                            if (x < 0) {
                                throw new IllegalArgumentException("neg");
                            }
                            r = x * 3 + 7;
                        } catch (IllegalArgumentException e) {
                            r = -100;
                        } finally {
                            r += 1;
                        }
                        return r;
                    }

                    private static int interfaceMerge(boolean flag) {
                        List<String> list = flag ? new ArrayList<>() : new LinkedList<>();
                        list.add("alpha");
                        list.add("beta");
                        return list.size();
                    }

                    public static String runAll() throws Throwable {
                        var sub = new SubHelper(7);
                        Runnable r = sub;
                        r.run();
                        MyAction a = sub;
                        a.run();
                        boolean isMarker = sub instanceof Marker;

                        IntOp op = x -> x * 3 + 1;
                        int lambdaRes = op.apply(9);

                        var rec1 = new UserRecord("Lukas", 99);
                        var rec2 = new UserRecord("Lukas", 99);
                        boolean recEq = rec1.equals(rec2) && rec1.name().equals("Lukas") && rec1.score() == 99;

                        int enumRes = Mode.FAST.scale(4) + Mode.SLOW.scale(3);
                        int staticInherited = SubHelper.staticAdd(12, 30);
                        int calc = secretCalc(10, 5);
                        int tc = tryCatchFlow(4) + tryCatchFlow(-1);
                        int listSize = interfaceMerge(true) + interfaceMerge(false);
                        staticCounter += 23;

                        var mh = MethodHandles.lookup().findStatic(
                                Math.class, "max", MethodType.methodType(int.class, int.class, int.class));
                        int mhRes = (int) mh.invokeExact(15, 29);

                        String formatted = formatArraysAndTypes(new int[]{1, 2, 3}, new String[]{"x"}, 9876543210L, 3.5);

                        return String.join("|",
                                "marker=" + isMarker,
                                "sub=" + sub.compute(5) + ":" + sub.state(),
                                "lambda=" + lambdaRes,
                                "rec=" + recEq,
                                "enum=" + enumRes,
                                "inh=" + staticInherited,
                                "calc=" + calc,
                                "tc=" + tc,
                                "list=" + listSize,
                                "cnt=" + staticCounter,
                                "const=" + CONST_INT,
                                "mh=" + mhRes,
                                "fmt=" + formatted
                        );
                    }
                }
                """);

        return sources;
    }

    private static Map<String, byte[]> fixtureResources() {
        var resources = new LinkedHashMap<String, byte[]>();
        resources.put("META-INF/MANIFEST.MF",
                "Manifest-Version: 1.0\r\nMain-Class: fixture.Entry\r\n\r\n".getBytes(StandardCharsets.UTF_8));
        resources.put("META-INF/DUMMY.SF", "fake signature".getBytes(StandardCharsets.UTF_8));
        resources.put("fabric.mod.json", """
                {
                  "schemaVersion": 1,
                  "id": "fixture",
                  "entrypoints": {
                    "main": ["fixture.Entry"],
                    "server": [{"adapter": "default", "value": "fixture.SubHelper::run"}]
                  }
                }
                """.getBytes(StandardCharsets.UTF_8));
        return resources;
    }

    @Test
    @SuppressWarnings("unchecked")
    void saltPlusParamPlusEncryptionPipelineExecutesIdentically() throws Exception {
        Path inputJar = ObfuscatorTestHarness.compileToJar(tempDir, "in_salt.jar", fixtureSources(), fixtureResources());
        String baseline = (String) ObfuscatorTestHarness.invokeStatic(inputJar, "fixture.Entry", "runAll");

        Path outputJar = tempDir.resolve("out_salt.jar");
        var stringEncrypt = new StringEncryptTransformer();
        // Exercise empty string encryption (minLength = 0)
        stringEncrypt.settings().stream()
                .filter(s -> s.key().equals("minLength"))
                .findFirst()
                .ifPresent(s -> ((dev.kxwie.studios.kxwieguard.transform.Setting<Integer>) s).setValue(0));

        Context.resetGlobalState();
        Exclusions.METHOD_SALTING.addMethod("fixture/Entry.runAll()Ljava/lang/String;");
        Exclusions.PARAMETER_OBFUSCATE.addMethod("fixture/Entry.runAll()Ljava/lang/String;");

        Context.newInstance()
                .computeFrames()
                .in(inputJar.toString())
                .out(outputJar.toString())
                .setAggressiveOverload(true)
                .initialize()
                .transform(
                        new MethodSaltTransformer(),
                        new ClassSaltTransformer(),
                        new MethodParameterObfuscationTransformer(),
                        new ConstantsFixTransformer(),
                        new IntegerEncryptTransformer(),
                        stringEncrypt
                )
                .exportJar();

        ObfuscatorTestHarness.verifyJarBytecode(outputJar);
        String actual = (String) ObfuscatorTestHarness.invokeStatic(outputJar, "fixture.Entry", "runAll");
        assertEquals(baseline, actual);
    }

    @Test
    void flowAndDeadCodePipelineExecutesIdentically() throws Exception {
        Path inputJar = ObfuscatorTestHarness.compileToJar(tempDir, "in_flow.jar", fixtureSources(), fixtureResources());
        String baseline = (String) ObfuscatorTestHarness.invokeStatic(inputJar, "fixture.Entry", "runAll");

        Path outputJar = tempDir.resolve("out_flow.jar");
        ObfuscatorTestHarness.obfuscate(
                inputJar,
                outputJar,
                true,
                false,
                new ClassSaltTransformer(),
                new ControlFlowFlatteningTransformer(),
                new ControlFlowShufflingTransformer(),
                new BogusJumpTransformer(),
                new ExceptionFlowTransformer(),
                new DeadCodeCleanTransformer()
        );

        ObfuscatorTestHarness.verifyJarBytecode(outputJar);
        String actual = (String) ObfuscatorTestHarness.invokeStatic(outputJar, "fixture.Entry", "runAll");
        assertEquals(baseline, actual);
    }

    @Test
    void referenceObfuscationAndRenamersPreserveResourcesAndBehavior() throws Exception {
        Path inputJar = ObfuscatorTestHarness.compileToJar(tempDir, "in_ref.jar", fixtureSources(), fixtureResources());
        String baseline = (String) ObfuscatorTestHarness.invokeStatic(inputJar, "fixture.Entry", "runAll");

        Path outputJar = tempDir.resolve("out_ref.jar");
        Context.resetGlobalState();
        Exclusions.TRIM.addMethod("fixture/Entry.runAll()Ljava/lang/String;");
        Exclusions.RENAME_METHOD.addMethod("fixture/Entry.runAll()Ljava/lang/String;");

        var ctx = Context.newInstance()
                .computeFrames()
                .in(inputJar.toString())
                .out(outputJar.toString())
                .setAggressiveOverload(true);
        ctx.referenceManager().addMethodCandidate("*");
        ctx.referenceManager().addFieldCandidate("*");
        ctx.initialize()
                .transform(
                        new TrimTransformer(),
                        new FieldRenameTransformer(),
                        new MethodRenameTransformer(),
                        new ClassRenameTransformer(),
                        new ReferenceObfuscationTransformer()
                )
                .exportJar();

        ObfuscatorTestHarness.verifyJarBytecode(outputJar);

        // Verify MANIFEST.MF is first entry and readable by JarInputStream.getManifest(), with remapped Main-Class
        String remappedMain;
        try (var jis = new JarInputStream(Files.newInputStream(outputJar))) {
            assertNotNull(jis.getManifest(), "MANIFEST.MF must be readable via JarInputStream.getManifest()");
            remappedMain = jis.getManifest().getMainAttributes().getValue("Main-Class");
            assertNotNull(remappedMain);
            assertNotEquals("fixture.Entry", remappedMain);
        }

        // Verify signature file was stripped and fabric.mod.json was remapped cleanly
        var entries = ObfuscatorTestHarness.readJarEntries(outputJar);
        assertFalse(entries.containsKey("META-INF/DUMMY.SF"), "Stale JAR signature files must be removed");
        assertTrue(entries.containsKey("fabric.mod.json"));
        var fabricJson = new Gson().fromJson(
                new String(entries.get("fabric.mod.json"), StandardCharsets.UTF_8), JsonObject.class);
        assertEquals(remappedMain,
                fabricJson.getAsJsonObject("entrypoints").getAsJsonArray("main").get(0).getAsString());

        String actual = (String) ObfuscatorTestHarness.invokeStatic(outputJar, remappedMain, "runAll");
        assertEquals(baseline, actual);
    }

    @Test
    void fabricModJsonWithoutEntrypointsIsPreserved() throws Exception {
        var resources = Map.of(
                "fabric.mod.json", "{\"schemaVersion\":1,\"id\":\"no_ep\"}".getBytes(StandardCharsets.UTF_8)
        );
        Path inputJar = ObfuscatorTestHarness.compileToJar(tempDir, "in_noep.jar",
                Map.of("fixture.Simple", "package fixture; public class Simple { public static int v() { return 1; } }"),
                resources);
        Path outputJar = tempDir.resolve("out_noep.jar");

        ObfuscatorTestHarness.obfuscate(inputJar, outputJar, false, false, new LineNumberTransformer());
        var entries = ObfuscatorTestHarness.readJarEntries(outputJar);
        assertTrue(entries.containsKey("fabric.mod.json"), "fabric.mod.json without entrypoints must not be deleted");
    }

    @Test
    void fullPipelineRunsRepeatedlyAndExecutesIdentically() throws Exception {
        Path inputJar = ObfuscatorTestHarness.compileToJar(tempDir, "in_full.jar", fixtureSources(), fixtureResources());
        String baseline = (String) ObfuscatorTestHarness.invokeStatic(inputJar, "fixture.Entry", "runAll");

        // Run 3 times consecutively in the same JVM to verify random decryptor/initializer choices and zero static state leak.
        for (int run = 0; run < 3; run++) {
            Path outputJar = tempDir.resolve("out_full_" + run + ".jar");
            Context.resetGlobalState();
            Exclusions.TRIM.addMethod("fixture/Entry.runAll()Ljava/lang/String;");
            Exclusions.RENAME_CLASS.addClass("fixture/Entry");
            Exclusions.RENAME_METHOD.addMethod("fixture/Entry.runAll()Ljava/lang/String;");
            Exclusions.METHOD_SALTING.addMethod("fixture/Entry.runAll()Ljava/lang/String;");
            Exclusions.PARAMETER_OBFUSCATE.addMethod("fixture/Entry.runAll()Ljava/lang/String;");

            var ctx = Context.newInstance()
                    .computeFrames()
                    .in(inputJar.toString())
                    .out(outputJar.toString())
                    .setAggressiveOverload(run % 2 == 0);
            ctx.referenceManager().addMethodCandidate("*");
            ctx.referenceManager().addFieldCandidate("*");

            var allTransformers = TransformerOrder.createTransformers().toArray(new Transformer[0]);
            ctx.initialize()
                    .transform(allTransformers)
                    .exportJar();

            ObfuscatorTestHarness.verifyJarBytecode(outputJar);
            String actual = (String) ObfuscatorTestHarness.invokeStatic(outputJar, "fixture.Entry", "runAll");
            assertEquals(baseline, actual, "Full pipeline output mismatch on run " + run);
        }
    }

    @Test
    void cliRunsEndToEndAndHandlesBadArguments() throws Exception {
        assertEquals(1, Main.run(new String[0]));
        assertEquals(1, Main.run(new String[]{"--exclusions=exclusions.json"}));
        assertEquals(1, Main.run(new String[]{"--config=config.json", "--seed=notanumber"}));

        Path ws = Files.createDirectories(tempDir.resolve("ws"));
        Context.setWorkspaceDir(ws.toFile());

        Path inputJar = ObfuscatorTestHarness.compileToJar(tempDir, "cli_in.jar", fixtureSources(), fixtureResources());
        Path outputJar = tempDir.resolve("nested/cli_out.jar");
        String baseline = (String) ObfuscatorTestHarness.invokeStatic(inputJar, "fixture.Entry", "runAll");

        String configJson = """
                {
                  "in": "%s",
                  "out": "%s",
                  "computeFrames": true,
                  "aggressiveOverload": true,
                  "transformers": {
                    "trim": { "enabled": true },
                    "renameFields": { "enabled": true },
                    "renameMethods": { "enabled": true },
                    "renameClasses": { "enabled": true, "widenAccess": true },
                    "localNames": { "enabled": true },
                    "lineNumbers": { "enabled": true },
                    "methodSalting": { "enabled": true },
                    "classSalting": { "enabled": true },
                    "methodParameterObfuscate": { "enabled": true },
                    "fixConstants": { "enabled": true },
                    "integerEncrypt": { "enabled": true },
                    "obfuscateNumbers": { "enabled": true },
                    "encryptStrings": { "enabled": true, "minLength": 1, "mode": "mixed" },
                    "controlFlowFlatten": { "enabled": true },
                    "controlFlowShuffle": { "enabled": true },
                    "bogusJumps": { "enabled": true, "density": 6 },
                    "exceptionFlow": { "enabled": true },
                    "cleanDeadCode": { "enabled": true },
                    "referenceObfuscate": { "enabled": true },
                    "stripMetadata": { "enabled": true }
                  }
                }
                """.formatted(
                inputJar.toString().replace("\\", "\\\\"),
                outputJar.toString().replace("\\", "\\\\")
        );
        Files.writeString(ws.resolve("config.json"), configJson);
        Files.writeString(ws.resolve("exclusions.json"), """
                {
                  "trim": { "method": ["fixture/Entry.runAll()Ljava/lang/String;"] },
                  "renameClasses": { "class": ["fixture/Entry"] },
                  "renameMethods": { "method": ["fixture/Entry.runAll()Ljava/lang/String;"] },
                  "methodSalting": { "method": ["fixture/Entry.runAll()Ljava/lang/String;"] },
                  "methodParameterObfuscate": { "method": ["fixture/Entry.runAll()Ljava/lang/String;"] }
                }
                """);
        Files.writeString(ws.resolve("references.json"), """
                {
                  "methods": ["*"],
                  "fields": ["*"]
                }
                """);

        int code = Main.run(new String[]{
                "--config=config.json",
                "--exclusions=exclusions.json",
                "--references=references.json",
                "--seed=20260200",
                "--verify",
                "--skipUpdateCheck"
        });
        assertEquals(0, code);
        assertTrue(Files.exists(outputJar));
        assertTrue(Files.exists(ws.resolve("mappings/latest.txt")));
        assertTrue(Files.exists(ws.resolve("mappings/proguard.map")));
        String proguardMap = Files.readString(ws.resolve("mappings/proguard.map"));
        assertTrue(proguardMap.contains("fixture.Entry -> fixture.Entry:"));

        ObfuscatorTestHarness.verifyJarBytecode(outputJar);
        String actual = (String) ObfuscatorTestHarness.invokeStatic(outputJar, "fixture.Entry", "runAll");
        assertEquals(baseline, actual);
    }

    @Test
    void java8InterfaceStringEncryptionUsesPublicStaticDecryptor() throws Exception {
        // Synthesize a V1_8 interface with a static method returning a String constant.
        var cw = new ClassWriter(ClassWriter.COMPUTE_FRAMES);
        cw.visit(Opcodes.V1_8, Opcodes.ACC_PUBLIC | Opcodes.ACC_INTERFACE | Opcodes.ACC_ABSTRACT,
                "fixture/J8Itf", null, "java/lang/Object", null);
        var mv = cw.visitMethod(Opcodes.ACC_PUBLIC | Opcodes.ACC_STATIC, "hello", "()Ljava/lang/String;", null, null);
        mv.visitCode();
        mv.visitLdcInsn("java8-interface-secret");
        mv.visitInsn(Opcodes.ARETURN);
        mv.visitMaxs(1, 0);
        mv.visitEnd();
        cw.visitEnd();

        Path inputJar = tempDir.resolve("in_j8itf.jar");
        try (var jos = new JarOutputStream(new FileOutputStream(inputJar.toFile()))) {
            jos.putNextEntry(new JarEntry("fixture/J8Itf.class"));
            jos.write(cw.toByteArray());
            jos.closeEntry();
        }

        Path outputJar = tempDir.resolve("out_j8itf.jar");
        ObfuscatorTestHarness.obfuscate(inputJar, outputJar, false, false, new StringEncryptTransformer());

        ObfuscatorTestHarness.verifyJarBytecode(outputJar);
        assertEquals("java8-interface-secret", ObfuscatorTestHarness.invokeStatic(outputJar, "fixture.J8Itf", "hello"));
    }

    @Test
    void largeStringPoolAndZeroSaltDoNotOverflowOrHang() throws Exception {
        var sb = new StringBuilder();
        sb.append("package fixture; public class BigStrings { public static int totalLen() { int n = 0;\n");
        String chunk = "A".repeat(400);
        for (int i = 0; i < 80; i++) {
            sb.append("  n += \"").append(chunk).append(i).append("\".length();\n");
        }
        sb.append("  int x = 0; for (int i = 0; i < 6; i++) { if (i == 0) x += 1; else if (i == 1) x += 2; else if (i == 2) x += 3; else if (i == 3) x += 4; else x += 5; }\n");
        sb.append("  return n + x; } }\n");

        Path inputJar = ObfuscatorTestHarness.compileToJar(
                tempDir, "in_big.jar", Map.of("fixture.BigStrings", sb.toString()), Map.of());
        int baseline = (int) ObfuscatorTestHarness.invokeStatic(inputJar, "fixture.BigStrings", "totalLen");

        Path outputJar = tempDir.resolve("out_big.jar");
        Context.resetGlobalState();
        var ctx = Context.newInstance()
                .computeFrames()
                .in(inputJar.toString())
                .out(outputJar.toString())
                .initialize();

        // Force zero salt on totalLen to verify ControlFlowFlatteningTransformer does not infinite-loop.
        var bigClass = ctx.forName("fixture/BigStrings");
        var totalLen = bigClass.findMethod("totalLen", "()I").orElseThrow();
        int saltSlot = totalLen.allocVar(org.objectweb.asm.Type.INT_TYPE);
        var initSalt = new org.objectweb.asm.tree.InsnList();
        initSalt.add(new org.objectweb.asm.tree.InsnNode(Opcodes.ICONST_0));
        initSalt.add(new org.objectweb.asm.tree.VarInsnNode(Opcodes.ISTORE, saltSlot));
        totalLen.insns().insert(initSalt);
        totalLen.makeSalt(0, saltSlot);

        ctx.transform(new StringEncryptTransformer(), new ControlFlowFlatteningTransformer())
                .exportJar();

        ObfuscatorTestHarness.verifyJarBytecode(outputJar);
        assertEquals(baseline, ObfuscatorTestHarness.invokeStatic(outputJar, "fixture.BigStrings", "totalLen"));
    }

    @Test
    void methodReferencesAndDiamondInterfacesSurviveFullPipeline() throws Exception {
        var sources = new LinkedHashMap<String, String>();
        sources.put("fixture.Left", "package fixture; public interface Left { String label(); }");
        sources.put("fixture.Right", "package fixture; public interface Right { String label(); }");
        sources.put("fixture.Diamond", """
                package fixture;
                import java.util.function.IntUnaryOperator;
                public class Diamond implements Left, Right {
                    @Override public String label() { return "diamond-ok"; }
                    private static int doubleIt(int v) { return v * 2; }
                    public static String check() {
                        Left l = new Diamond();
                        Right r = new Diamond();
                        IntUnaryOperator fn = Diamond::doubleIt;
                        return l.label() + ":" + r.label() + ":" + fn.applyAsInt(21);
                    }
                }
                """);

        Path inputJar = ObfuscatorTestHarness.compileToJar(tempDir, "in_diamond.jar", sources, Map.of());
        String baseline = (String) ObfuscatorTestHarness.invokeStatic(inputJar, "fixture.Diamond", "check");
        assertEquals("diamond-ok:diamond-ok:42", baseline);

        Path outputJar = tempDir.resolve("out_diamond.jar");
        Context.resetGlobalState();
        Exclusions.TRIM.addMethod("fixture/Diamond.check()Ljava/lang/String;");
        Exclusions.RENAME_CLASS.addClass("fixture/Diamond");
        Exclusions.RENAME_METHOD.addMethod("fixture/Diamond.check()Ljava/lang/String;");
        Exclusions.METHOD_SALTING.addMethod("fixture/Diamond.check()Ljava/lang/String;");
        Exclusions.PARAMETER_OBFUSCATE.addMethod("fixture/Diamond.check()Ljava/lang/String;");

        var ctx = Context.newInstance()
                .computeFrames()
                .in(inputJar.toString())
                .out(outputJar.toString())
                .setAggressiveOverload(true);
        ctx.referenceManager().addMethodCandidate("*");
        ctx.referenceManager().addFieldCandidate("*");
        ctx.initialize()
                .transform(TransformerOrder.createTransformers().toArray(new Transformer[0]))
                .exportJar();

        ObfuscatorTestHarness.verifyJarBytecode(outputJar);
        assertEquals(baseline, ObfuscatorTestHarness.invokeStatic(outputJar, "fixture.Diamond", "check"));
    }

    @Test
    @SuppressWarnings("unchecked")
    void aesStringModeAndNumberObfuscationPreserveExactValues() throws Exception {
        var sources = Map.of("fixture.NumericsAndAes", """
                package fixture;
                public class NumericsAndAes {
                    public static String check() {
                        long l1 = 0L;
                        long l2 = 1L;
                        long l3 = Long.MIN_VALUE;
                        long l4 = 0xCAFEBABE12345678L;
                        float f1 = -0.0f;
                        float f2 = Float.NaN;
                        float f3 = 3.1415927f;
                        double d1 = -0.0;
                        double d2 = Double.NEGATIVE_INFINITY;
                        double d3 = 2.718281828459045;
                        String s1 = "AES-256-CBC UTF-8: Österreich 日本語";
                        String s2 = "";
                        return l1 + "|" + l2 + "|" + l3 + "|" + l4
                                + "|" + Float.floatToRawIntBits(f1)
                                + "|" + Float.isNaN(f2)
                                + "|" + f3
                                + "|" + Double.doubleToRawLongBits(d1)
                                + "|" + Double.isInfinite(d2)
                                + "|" + d3
                                + "|" + s1 + "|" + s2.length();
                    }
                }
                """);

        Path inputJar = ObfuscatorTestHarness.compileToJar(tempDir, "in_aes_num.jar", sources, Map.of());
        String baseline = (String) ObfuscatorTestHarness.invokeStatic(inputJar, "fixture.NumericsAndAes", "check");

        Path outputJar = tempDir.resolve("out_aes_num.jar");
        var stringEncrypt = new StringEncryptTransformer();
        stringEncrypt.settings().stream().filter(s -> s.key().equals("mode")).findFirst()
                .ifPresent(s -> ((Setting<String>) s).setValue("aes"));
        stringEncrypt.settings().stream().filter(s -> s.key().equals("minLength")).findFirst()
                .ifPresent(s -> ((Setting<Integer>) s).setValue(0));

        ObfuscatorTestHarness.obfuscate(
                inputJar,
                outputJar,
                false,
                false,
                new ClassSaltTransformer(),
                new NumberObfuscationTransformer(),
                stringEncrypt
        );

        var verify = BytecodeVerifier.verify(outputJar.toFile(), null);
        assertTrue(verify.ok(), "Verification errors: " + verify.errors());
        assertEquals(baseline, ObfuscatorTestHarness.invokeStatic(outputJar, "fixture.NumericsAndAes", "check"));
    }

    @Test
    void classRenameWidensPackagePrivateAccessAndMetadataStripWorks() throws Exception {
        var sources = new LinkedHashMap<String, String>();
        sources.put("fixture.pkg.InternalWorker", """
                package fixture.pkg;
                class InternalWorker {
                    int base = 19;
                    int compute(int x) { return base + x; }
                }
                """);
        sources.put("fixture.pkg.PublicApi", """
                package fixture.pkg;
                public class PublicApi {
                    private static int helper(int x) { return x * 2; }
                    public static int run() {
                        var w = new InternalWorker();
                        return w.compute(helper(11));
                    }
                }
                """);

        Path inputJar = ObfuscatorTestHarness.compileToJar(tempDir, "in_pkg.jar", sources, Map.of());
        assertEquals(41, ObfuscatorTestHarness.invokeStatic(inputJar, "fixture.pkg.PublicApi", "run"));

        Path outputJar = tempDir.resolve("out_pkg.jar");
        Context.resetGlobalState();
        Exclusions.RENAME_CLASS.addClass("fixture/pkg/PublicApi");
        Exclusions.RENAME_METHOD.addMethod("fixture/pkg/PublicApi.run()I");

        Context.newInstance()
                .computeFrames()
                .in(inputJar.toString())
                .out(outputJar.toString())
                .initialize()
                .transform(
                        new FieldRenameTransformer(),
                        new MethodRenameTransformer(),
                        new ClassRenameTransformer(),
                        new MetadataStripTransformer()
                )
                .exportJar();

        ObfuscatorTestHarness.verifyJarBytecode(outputJar);
        assertEquals(41, ObfuscatorTestHarness.invokeStatic(outputJar, "fixture.pkg.PublicApi", "run"));

        var entries = ObfuscatorTestHarness.readJarEntries(outputJar);
        var node = new ClassNode();
        new ClassReader(entries.get("fixture/pkg/PublicApi.class")).accept(node, 0);
        assertNull(node.sourceFile);
        var privateHelper = node.methods.stream().filter(m -> (m.access & Opcodes.ACC_PRIVATE) != 0).findFirst().orElseThrow();
        assertTrue((privateHelper.access & Opcodes.ACC_SYNTHETIC) != 0);
    }

    @Test
    void initOrderDynamicStackLookupWorksEndToEnd() throws Exception {
        var sources = new LinkedHashMap<String, String>();
        sources.put("fixture.OrderDep", """
                package fixture;
                public class OrderDep {
                    public static int val() { return 77; }
                }
                """);
        sources.put("fixture.OrderBoot", """
                package fixture;
                public class OrderBoot {
                    public static int run() {
                        return OrderDep.val() + 23;
                    }
                }
                """);

        Path inputJar = ObfuscatorTestHarness.compileToJar(tempDir, "in_order.jar", sources, Map.of());
        Path outputJar = tempDir.resolve("out_order.jar");

        Context.resetGlobalState();
        var ctx = Context.newInstance()
                .computeFrames()
                .in(inputJar.toString())
                .out(outputJar.toString())
                .initialize();
        ctx.initOrder().add("fixture/OrderBoot", "fixture/OrderDep");
        ctx.transform(new ClassSaltTransformer(), new IntegerEncryptTransformer())
                .exportJar();

        ObfuscatorTestHarness.verifyJarBytecode(outputJar);
        assertEquals(100, ObfuscatorTestHarness.invokeStatic(outputJar, "fixture.OrderBoot", "run"));
    }
}
