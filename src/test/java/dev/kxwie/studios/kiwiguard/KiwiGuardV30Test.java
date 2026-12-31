package dev.kxwie.studios.kiwiguard;

import dev.kxwie.studios.kiwiguard.context.Context;
import dev.kxwie.studios.kiwiguard.exclude.Exclusions;
import dev.kxwie.studios.kiwiguard.transform.Setting;
import dev.kxwie.studios.kiwiguard.transform.Transformer;
import dev.kxwie.studios.kiwiguard.transform.impl.data.ArithmeticObfuscationTransformer;
import dev.kxwie.studios.kiwiguard.transform.impl.data.StaticArrayShieldTransformer;
import dev.kxwie.studios.kiwiguard.transform.impl.data.ints.IntegerEncryptTransformer;
import dev.kxwie.studios.kiwiguard.transform.impl.data.strings.StringEncryptTransformer;
import dev.kxwie.studios.kiwiguard.transform.impl.flow.BogusJumpTransformer;
import dev.kxwie.studios.kiwiguard.transform.impl.flow.ControlFlowFlatteningTransformer;
import dev.kxwie.studios.kiwiguard.transform.impl.flow.ExceptionFlowTransformer;
import dev.kxwie.studios.kiwiguard.transform.impl.flow.SwitchObfuscationTransformer;
import dev.kxwie.studios.kiwiguard.transform.impl.rename.MethodMergeTransformer;
import dev.kxwie.studios.kiwiguard.transform.impl.salt.ClassSaltTransformer;
import dev.kxwie.studios.kiwiguard.transform.impl.vm.BytecodeVirtualizerTransformer;
import dev.kxwie.studios.kiwiguard.utils.MathPermutations;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.objectweb.asm.ClassReader;
import org.objectweb.asm.Opcodes;
import org.objectweb.asm.tree.*;

import java.io.File;
import java.lang.reflect.InvocationTargetException;
import java.net.URL;
import java.net.URLClassLoader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.*;

import static org.junit.jupiter.api.Assertions.*;

class KiwiGuardV30Test implements Opcodes {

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
    void staticArrayShieldDeletesPlaintextFieldsAndPreservesRuntimeBehavior() throws Exception {
        var sources = Map.of("v30.ArrayVault", """
                package v30;
                public class ArrayVault {
                    private static final int[] ROUND_MUL = {
                            0x9E3779B9, 0x85EBCA6B, 0xC2B2AE35, 0x27D4EB2F,
                            0x165667B1, 0x45D9F3B, -1337, 0
                    };
                    private static final byte[] FLAG_CT = {
                            (byte) 0xDE, (byte) 0xAD, (byte) 0xBE, (byte) 0xEF,
                            (byte) 0x42, (byte) 0x7F, (byte) 0x80, (byte) 0x00, (byte) 0x11
                    };
                    private static final int[] ESCAPED = {10, 20, 30};

                    public static int[] getEscaped() {
                        return ESCAPED;
                    }

                    public static int probeOob() {
                        return ROUND_MUL[99];
                    }

                    public static String run() {
                        int acc = 0;
                        for (int i = 0; i < ROUND_MUL.length; i++) {
                            acc = Integer.rotateLeft(acc ^ ROUND_MUL[i], 5) + i;
                        }
                        int enhancedSum = 0;
                        for (int v : ROUND_MUL) {
                            enhancedSum ^= v;
                        }
                        int bAcc = 0;
                        for (int i = 0; i < FLAG_CT.length; i++) {
                            bAcc = (bAcc * 31) + FLAG_CT[i];
                        }
                        int escSum = 0;
                        for (int v : getEscaped()) escSum += v;
                        return acc + "|" + enhancedSum + "|" + bAcc + "|" + ROUND_MUL.length + "|" + FLAG_CT.length + "|" + escSum;
                    }
                }
                """);

        Path inJar = ObfuscatorTestHarness.compileToJar(tempDir, "in_arr.jar", sources, Map.of());
        String baseline = (String) ObfuscatorTestHarness.invokeStatic(inJar, "v30.ArrayVault", "run");

        Path outJar = tempDir.resolve("out_arr.jar");
        var shield = new StaticArrayShieldTransformer();
        ObfuscatorTestHarness.obfuscate(
                inJar,
                outJar,
                false,
                false,
                new ClassSaltTransformer(),
                shield,
                new ArithmeticObfuscationTransformer()
        );

        assertEquals(2, shield.changes(), "Both ROUND_MUL and FLAG_CT should be shielded");
        ObfuscatorTestHarness.verifyJarBytecode(outJar);

        var entries = ObfuscatorTestHarness.readJarEntries(outJar);
        var cn = new ClassNode();
        new ClassReader(entries.get("v30/ArrayVault.class")).accept(cn, 0);
        assertFalse(cn.fields.stream().anyMatch(f -> f.name.equals("ROUND_MUL")), "Plaintext ROUND_MUL field must be deleted");
        assertFalse(cn.fields.stream().anyMatch(f -> f.name.equals("FLAG_CT")), "Plaintext FLAG_CT field must be deleted");
        assertTrue(cn.fields.stream().anyMatch(f -> f.name.equals("ESCAPED")), "Escaping array field must be safely preserved");

        String actual = (String) ObfuscatorTestHarness.invokeStatic(outJar, "v30.ArrayVault", "run");
        assertEquals(baseline, actual);

        var ex = assertThrows(InvocationTargetException.class,
                () -> ObfuscatorTestHarness.invokeStatic(outJar, "v30.ArrayVault", "probeOob"));
        assertInstanceOf(ArrayIndexOutOfBoundsException.class, ex.getCause());

        String oracleOwner = null;
        String oracleGetter = null;
        var runMethod = cn.methods.stream().filter(m -> "run".equals(m.name)).findFirst().orElseThrow();
        for (var insn : runMethod.instructions) {
            if (insn instanceof MethodInsnNode mi && "(II)I".equals(mi.desc) && !mi.owner.startsWith("java/")) {
                oracleOwner = mi.owner;
                oracleGetter = mi.name;
                break;
            }
        }
        assertNotNull(oracleOwner, "ArrayVault.run must call generated StaticArrayShield oracle");
        var oracleCn = new ClassNode();
        new ClassReader(entries.get(oracleOwner + ".class")).accept(oracleCn, 0);
        assertNoSplitMixConstants(oracleCn, "StaticArrayShield oracle");

        try (var loader = new URLClassLoader(new URL[]{outJar.toUri().toURL()}, ClassLoader.getPlatformClassLoader())) {
            var cls = Class.forName(oracleOwner.replace('/', '.'), true, loader);
            var getter = cls.getDeclaredMethod(oracleGetter, int.class, int.class);
            getter.setAccessible(true);
            int spoofed = (int) getter.invoke(null, 0, 0);
            assertNotEquals(0x9E3779B9, spoofed, "Spoofed foreign reflection call to StackWalker-bound array oracle must not leak plaintext");
        }
    }

    @Test
    void realControlFlowFlatteningAndTrapDispatchPassVerifyAndRunComplexLogic() throws Exception {
        var sources = Map.of("v30.FlowStress", """
                package v30;
                public class FlowStress {
                    private static int initState;
                    private final int base;

                    static {
                        int s = 7;
                        for (int i = 0; i < 6; i++) {
                            s = (i % 2 == 0) ? (s * 3 + 1) : (s ^ (i * 11));
                        }
                        initState = s;
                    }

                    public FlowStress(int seed) {
                        super();
                        int t = seed > 0 ? seed * 2 + 5 : -seed + 13;
                        if ((t & 1) == 0) {
                            this.base = t + initState;
                        } else {
                            this.base = t ^ initState;
                        }
                    }

                    public int multiLoopAndTernary(int n) {
                        int[] ints = {3, 7, 11, 19, 29};
                        int acc = base;
                        for (int a : ints) {
                            acc = (a > 10 ? acc + a : acc ^ a) + (n & 3);
                        }
                        long[] longs = {100L, 200L, 300L};
                        long lAcc = acc;
                        for (long b : longs) {
                            lAcc = (lAcc * 5L) ^ b;
                        }
                        String[] words = {"alpha", "beta", "gamma"};
                        int sLen = 0;
                        for (String w : words) {
                            sLen += w.length() > 4 ? w.length() * 2 : w.length();
                        }
                        switch (n & 3) {
                            case 0 -> acc += (int) lAcc + sLen;
                            case 1 -> acc -= (int) lAcc - sLen;
                            case 2 -> acc ^= (int) (lAcc >>> 3) + sLen;
                            default -> acc += sLen * 7;
                        }
                        try {
                            if (n < 0) throw new IllegalArgumentException("neg");
                            acc += n * 17;
                        } catch (IllegalArgumentException e) {
                            acc ^= 0x55AA;
                        } finally {
                            acc += 1;
                        }
                        return acc;
                    }

                    public static String run() {
                        var sb = new StringBuilder();
                        for (int seed : new int[]{-5, 0, 1, 12, 42}) {
                            var fs = new FlowStress(seed);
                            for (int n : new int[]{-3, 0, 1, 2, 3, 17}) {
                                sb.append(fs.multiLoopAndTernary(n)).append(',');
                            }
                        }
                        return sb.toString();
                    }
                }
                """);

        Path inJar = ObfuscatorTestHarness.compileToJar(tempDir, "in_flow30.jar", sources, Map.of());
        String baseline = (String) ObfuscatorTestHarness.invokeStatic(inJar, "v30.FlowStress", "run");

        Path outJar = tempDir.resolve("out_flow30.jar");
        var cff = new ControlFlowFlatteningTransformer();
        var trap = new ExceptionFlowTransformer();
        ObfuscatorTestHarness.obfuscate(
                inJar,
                outJar,
                false,
                false,
                new ClassSaltTransformer(),
                new BogusJumpTransformer(),
                new SwitchObfuscationTransformer(),
                cff,
                trap
        );

        assertTrue(cff.changes() >= 3, "Expected CFF to flatten constructor, clinit, and methods");
        assertTrue(trap.changes() >= 1, "Expected TrapDispatch to convert live transitions");
        ObfuscatorTestHarness.verifyJarBytecode(outJar);

        var entries = ObfuscatorTestHarness.readJarEntries(outJar);
        boolean foundStacklessTrapEx = false;
        for (var e : entries.entrySet()) {
            if (!e.getKey().endsWith(".class")) continue;
            var cn = new ClassNode();
            new ClassReader(e.getValue()).accept(cn, 0);
            if ("java/lang/RuntimeException".equals(cn.superName)
                    && cn.methods.stream().anyMatch(m -> "fillInStackTrace".equals(m.name))) {
                foundStacklessTrapEx = true;
            }
        }
        assertTrue(foundStacklessTrapEx, "Expected generated stackless TrapException subclass");

        var targetCn = new ClassNode();
        new ClassReader(entries.get("v30/FlowStress.class")).accept(targetCn, 0);
        var targetMethod = targetCn.methods.stream()
                .filter(m -> "multiLoopAndTernary".equals(m.name))
                .findFirst().orElseThrow();
        int maxLookupCases = 0;
        for (var insn : targetMethod.instructions) {
            if (insn instanceof LookupSwitchInsnNode ls) {
                maxLookupCases = Math.max(maxLookupCases, ls.keys.size());
            }
        }
        assertTrue(maxLookupCases >= 10, "Expected unified rolling-key LOOKUPSWITCH with real + decoy cases, got " + maxLookupCases);
        assertTrue(targetMethod.tryCatchBlocks.size() >= 3, "Expected overlapping live trap try-catch ranges");

        String actual = (String) ObfuscatorTestHarness.invokeStatic(outJar, "v30.FlowStress", "run");
        assertEquals(baseline, actual);
    }

    @Test
    @SuppressWarnings("unchecked")
    void bytecodeVirtualizerExecutesClockworkFeistelKeygenBitExactAndObfuscatesVmRuntime() throws Exception {
        var sources = new LinkedHashMap<String, String>();
        sources.put("dev.kxwie.studios.kiwiguard.annotations.KiwiVirtualize", """
                package dev.kxwie.studios.kiwiguard.annotations;
                import java.lang.annotation.*;
                @Retention(RetentionPolicy.CLASS)
                @Target({ElementType.METHOD, ElementType.TYPE})
                public @interface KiwiVirtualize {}
                """);
        sources.put("v30.ClockworkKeygen", """
                package v30;
                import dev.kxwie.studios.kiwiguard.annotations.KiwiVirtualize;

                public class ClockworkKeygen {
                    private static final int[] ROUND_MUL = {
                            0x9E3779B9, 0x85EBCA6B, 0xC2B2AE35, 0x27D4EB2F,
                            0x165667B1, 0x45D9F3B, 0x7FEB352D, 0x846CA68B
                    };
                    private static final byte[] SBOX = {
                            0x63, 0x7C, 0x77, 0x7B, (byte) 0xF2, 0x6B, 0x6F, (byte) 0xC5,
                            0x30, 0x01, 0x67, 0x2B, (byte) 0xFE, (byte) 0xD7, (byte) 0xAB, 0x76
                    };

                    @KiwiVirtualize
                    public static long deriveLicense(String user, int tier, long seed) {
                        byte[] raw = user.getBytes(java.nio.charset.StandardCharsets.UTF_8);
                        int lo = tier ^ 0x5A3C91E7;
                        int hi = (int) (seed ^ (seed >>> 32));
                        for (int i = 0; i < raw.length; i++) {
                            int b = raw[i] & 0xFF;
                            int s = SBOX[(b + i) & 15] & 0xFF;
                            lo = Integer.rotateLeft(lo ^ (b * 0x1000193 + s), (i & 7) + 3);
                            hi = (hi + lo) ^ ROUND_MUL[i & 7];
                        }
                        for (int r = 0; r < 8; r++) {
                            int f = (hi * ROUND_MUL[r]) ^ (hi >>> 13) ^ (r * 0x9E37);
                            switch (r & 3) {
                                case 0 -> f ^= (SBOX[hi & 15] & 0xFF) << 4;
                                case 1 -> f += (SBOX[(hi >>> 4) & 15] & 0xFF) * 17;
                                case 2 -> f -= (lo & 0xFF) ^ r;
                                default -> f ^= Integer.rotateRight(hi, 7);
                            }
                            int nextLo = hi;
                            int nextHi = lo ^ f;
                            lo = nextLo;
                            hi = nextHi;
                        }
                        long combined = (((long) hi) << 32) | (lo & 0xFFFFFFFFL);
                        return combined ^ (seed * 0xBF58476D1CE4E5B9L);
                    }

                    public static String runVectors() {
                        String[] users = {"", "Lukas", "kiwi-guard-v3", "clockwork-feistel-2026", "admin@kxwie.dev"};
                        int[] tiers = {0, 1, 7, -1, 0x7FFFFFFF};
                        long[] seeds = {0L, 1L, -1L, 0xCAFEBABE12345678L, Long.MIN_VALUE};
                        var sb = new StringBuilder();
                        for (int i = 0; i < users.length; i++) {
                            long k = deriveLicense(users[i], tiers[i], seeds[i]);
                            sb.append(Long.toHexString(k)).append('|');
                        }
                        return sb.toString();
                    }
                }
                """);

        Path inJar = ObfuscatorTestHarness.compileToJar(tempDir, "in_vm.jar", sources, Map.of());
        String baseline = (String) ObfuscatorTestHarness.invokeStatic(inJar, "v30.ClockworkKeygen", "runVectors");

        Path outJar = tempDir.resolve("out_vm.jar");
        var vmPass = new BytecodeVirtualizerTransformer();
        for (var s : vmPass.settings()) {
            if (s.key().equals("annotationsOnly")) ((Setting<Boolean>) s).setValue(true);
        }
        var mba = new ArithmeticObfuscationTransformer();
        for (var s : mba.settings()) {
            if (s.key().equals("density")) ((Setting<Integer>) s).setValue(1);
        }

        ObfuscatorTestHarness.obfuscate(
                inJar,
                outJar,
                false,
                false,
                new ClassSaltTransformer(),
                new StaticArrayShieldTransformer(),
                new StringEncryptTransformer(),
                vmPass,
                mba,
                new ControlFlowFlatteningTransformer()
        );

        assertEquals(1, vmPass.changes(), "deriveLicense should be virtualized");
        ObfuscatorTestHarness.verifyJarBytecode(outJar);

        var entries = ObfuscatorTestHarness.readJarEntries(outJar);
        var keygenCn = new ClassNode();
        new ClassReader(entries.get("v30/ClockworkKeygen.class")).accept(keygenCn, 0);
        assertFalse(keygenCn.fields.stream().anyMatch(f -> "ROUND_MUL".equals(f.name)), "ROUND_MUL must be shielded & deleted");
        assertFalse(keygenCn.fields.stream().anyMatch(f -> "SBOX".equals(f.name)), "SBOX must be shielded & deleted");

        var deriveMethod = keygenCn.methods.stream()
                .filter(m -> "deriveLicense".equals(m.name))
                .findFirst().orElseThrow();
        String vmClassName = null;
        for (var insn : deriveMethod.instructions) {
            if (insn instanceof MethodInsnNode mi && mi.desc.contains("[J[Ljava/lang/Object;")) {
                vmClassName = mi.owner;
            }
        }
        assertNotNull(vmClassName, "deriveLicense should delegate to generated VM interpreter");
        assertTrue(deriveMethod.instructions.size() < 45, "Virtualized method should be replaced by compact VM stub");

        var vmCn = new ClassNode();
        new ClassReader(entries.get(vmClassName + ".class")).accept(vmCn, 0);
        assertNoSplitMixConstants(vmCn, "VM runtime class");
        boolean vmFlattenedAndMba = false;
        for (var m : vmCn.methods) {
            int lookupSwitches = 0;
            for (var insn : m.instructions) {
                if (insn instanceof LookupSwitchInsnNode) lookupSwitches++;
            }
            if (lookupSwitches >= 2 && m.instructions.size() > 500) {
                vmFlattenedAndMba = true;
            }
        }
        assertTrue(vmFlattenedAndMba, "Generated VM interpreter exec loop itself must be obfuscated with MBA + CFF");

        String actual = (String) ObfuscatorTestHarness.invokeStatic(outJar, "v30.ClockworkKeygen", "runVectors");
        assertEquals(baseline, actual, "Virtualized Clockwork Feistel keygen must be bit-exact across all test vectors");

        String execMethodName = null;
        for (var insn : deriveMethod.instructions) {
            if (insn instanceof MethodInsnNode mi && mi.owner.equals(vmClassName)) {
                execMethodName = mi.name;
                break;
            }
        }
        assertNotNull(execMethodName);
        final String finalVmClass = vmClassName.replace('/', '.');
        final String finalExecName = execMethodName;
        try (var loader = new URLClassLoader(new URL[]{outJar.toUri().toURL()}, ClassLoader.getPlatformClassLoader())) {
            var vmCls = Class.forName(finalVmClass, true, loader);
            var execM = vmCls.getDeclaredMethod(finalExecName,
                    java.lang.invoke.MethodHandles.Lookup.class, int.class, int.class, long[].class, Object[].class);
            execM.setAccessible(true);
            assertThrows(InvocationTargetException.class, () -> execM.invoke(null,
                    java.lang.invoke.MethodHandles.lookup(), 0, 0, new long[16], new Object[16]),
                    "Direct spoofed call to StackWalker-bound VM runtime must corrupt token/opcode stream");
        }
    }

    @Test
    @SuppressWarnings("unchecked")
    void ephemeralStackWalkerStringsLeaveZeroCachesAndRejectSpoofedCalls() throws Exception {
        var sources = Map.of("v30.SecretHolder", """
                package v30;
                public class SecretHolder {
                    public static String alpha() {
                        return "TOP-SECRET-API-KEY-987654321";
                    }
                    public static String beta() {
                        return "UTF8-Österreich-日本語-Token";
                    }
                    public static String combined() {
                        return alpha() + "::" + beta();
                    }
                }
                """);

        Path inJar = ObfuscatorTestHarness.compileToJar(tempDir, "in_eph.jar", sources, Map.of());
        String baseline = (String) ObfuscatorTestHarness.invokeStatic(inJar, "v30.SecretHolder", "combined");

        Path outJar = tempDir.resolve("out_eph.jar");
        var strPass = new StringEncryptTransformer();
        for (var s : strPass.settings()) {
            if (s.key().equals("mode")) ((Setting<String>) s).setValue("ephemeral");
        }

        ObfuscatorTestHarness.obfuscate(inJar, outJar, false, false, new ClassSaltTransformer(), strPass);
        ObfuscatorTestHarness.verifyJarBytecode(outJar);

        var entries = ObfuscatorTestHarness.readJarEntries(outJar);
        byte[] bytes = entries.get("v30/SecretHolder.class");
        assertNotNull(bytes);
        String raw = new String(bytes, StandardCharsets.ISO_8859_1);
        assertFalse(raw.contains("TOP-SECRET-API-KEY"), "Plaintext must not exist in classfile");

        var cn = new ClassNode();
        new ClassReader(bytes).accept(cn, 0);
        assertNoSplitMixConstants(cn, "Ephemeral SecretHolder class");

        boolean hasStringArrField = cn.fields.stream().anyMatch(f -> "[Ljava/lang/String;".equals(f.desc));
        boolean hasObjCacheField = cn.fields.stream().anyMatch(f -> "[Ljava/lang/Object;".equals(f.desc));
        assertFalse(hasStringArrField, "Ephemeral StackWalker mode must not create static String[] pool");
        assertFalse(hasObjCacheField, "Ephemeral StackWalker mode must not create static Object[] cache");

        boolean callsIntern = false;
        boolean usesStackWalker = false;
        String decryptorName = null;
        for (var m : cn.methods) {
            if ("(Ljava/lang/String;II)Ljava/lang/String;".equals(m.desc)) {
                decryptorName = m.name;
            }
            for (var insn : m.instructions) {
                if (insn instanceof MethodInsnNode mi) {
                    if ("java/lang/String".equals(mi.owner) && "intern".equals(mi.name)) callsIntern = true;
                    if ("java/lang/StackWalker".equals(mi.owner)) usesStackWalker = true;
                }
            }
        }
        assertFalse(callsIntern, "Ephemeral decryptor must never call String.intern()");
        assertTrue(usesStackWalker, "Ephemeral decryptor must bind decryption via StackWalker");
        assertNotNull(decryptorName);

        String actual = (String) ObfuscatorTestHarness.invokeStatic(outJar, "v30.SecretHolder", "combined");
        assertEquals(baseline, actual);

        var alphaMethod = cn.methods.stream().filter(m -> "alpha".equals(m.name)).findFirst().orElseThrow();
        String encryptedBlob = null;
        Integer firstIntArg = null;
        for (var insn : alphaMethod.instructions) {
            if (insn instanceof LdcInsnNode ldc && ldc.cst instanceof String s) {
                encryptedBlob = s;
            } else if (encryptedBlob != null && firstIntArg == null && insn instanceof LdcInsnNode ldc && ldc.cst instanceof Integer iv) {
                firstIntArg = iv;
            }
        }
        assertNotNull(encryptedBlob);
        assertNotNull(firstIntArg);

        try (var loader = new URLClassLoader(new URL[]{outJar.toUri().toURL()}, ClassLoader.getPlatformClassLoader())) {
            var cls = Class.forName("v30.SecretHolder", true, loader);
            var dec = cls.getDeclaredMethod(decryptorName, String.class, int.class, int.class);
            dec.setAccessible(true);
            String spoofed = (String) dec.invoke(null, encryptedBlob, firstIntArg, 0);
            assertNotEquals("TOP-SECRET-API-KEY-987654321", spoofed,
                    "Direct spoofed call to StackWalker-bound decryptor must fail to recover plaintext");
        }
    }

    @Test
    @SuppressWarnings("unchecked")
    void nonlinearMbaMethodMergeAndMaxPresetCliWorkEndToEnd() throws Exception {
        var rng = new Random(12345L);
        for (int i = 0; i < 200; i++) {
            var p32 = MathPermutations.QuadPoly32.random(rng);
            int x32 = rng.nextInt();
            assertEquals(x32, p32.inverse(p32.eval(x32)));

            var p64 = MathPermutations.QuadPoly64.random(rng);
            long x64 = rng.nextLong();
            assertEquals(x64, p64.inverse(p64.eval(x64)));
        }
        var twin = MathPermutations.DisguisedTwinPoly32.random(rng);
        for (int i = 0; i < 10_000; i++) {
            int x = rng.nextInt();
            assertNotEquals(twin.evalA(x), twin.evalB(x), "DisguisedTwinPoly32 must never collide");
        }

        var sources = new LinkedHashMap<String, String>();
        sources.put("v30.MaxApp", """
                package v30;
                import java.util.function.IntUnaryOperator;

                public class MaxApp {
                    private static final int[] WEIGHTS = {11, 23, 37, 53, 71, 89};
                    public static String output = "";

                    private static int helperA(int x, int y) {
                        return (x * y) ^ ((x << 3) + (y >>> 2)) - (-x);
                    }

                    private static int helperB(int x, int y) {
                        return (x == y ? 99 : (x != y ? (x >> 1) ^ (y * 3) : 0));
                    }

                    private static long helperLong(long a, long b) {
                        return ((a + b) ^ (a - b)) + (a & b) - (a | b);
                    }

                    private static String helperStr(int v) {
                        return "v=" + v;
                    }

                    public static void main(String[] args) {
                        IntUnaryOperator fn = k -> helperA(k, k + 7) ^ helperB(k, 5);
                        int sum = 0;
                        for (int i = 0; i < WEIGHTS.length; i++) {
                            int w = WEIGHTS[i];
                            sum += fn.applyAsInt(w) + helperA(w, i) + helperB(w, w);
                        }
                        long lv = helperLong(0x123456789ABCDEF0L, -9876543210123L);
                        output = helperStr(sum) + "|" + lv + "|" + args.length;
                    }
                }
                """);
        var resources = Map.of(
                "META-INF/MANIFEST.MF",
                "Manifest-Version: 1.0\r\nMain-Class: v30.MaxApp\r\n\r\n".getBytes(StandardCharsets.UTF_8)
        );

        Path inJar = ObfuscatorTestHarness.compileToJar(tempDir, "in_max.jar", sources, resources);
        String baseline = runMainCaptureOutput(inJar);
        assertTrue(baseline.startsWith("v="), baseline);

        Path mergeJar = tempDir.resolve("out_merge.jar");
        var mergePass = new MethodMergeTransformer();
        var mbaPass = new ArithmeticObfuscationTransformer();
        for (var s : mbaPass.settings()) {
            if (s.key().equals("density")) ((Setting<Integer>) s).setValue(1);
        }
        var intPass = new IntegerEncryptTransformer();
        for (var s : intPass.settings()) {
            if (s.key().equals("encryptSmallInts")) ((Setting<Boolean>) s).setValue(true);
        }
        ObfuscatorTestHarness.obfuscate(inJar, mergeJar, false, false, new ClassSaltTransformer(), mergePass, intPass, mbaPass);
        assertTrue(mergePass.changes() >= 4, "Expected MethodMergeTransformer to merge both exact and erased private static methods");
        ObfuscatorTestHarness.verifyJarBytecode(mergeJar);
        assertEquals(baseline, runMainCaptureOutput(mergeJar));

        Path maxJar = tempDir.resolve("out_max.jar");
        int code = Main.run(new String[]{
                "--in=" + inJar,
                "--out=" + maxJar,
                "--preset=max",
                "--seed=300000",
                "--verify",
                "--skipUpdateCheck"
        });
        assertEquals(0, code, "--preset=max must succeed and pass --verify");
        assertEquals(baseline, runMainCaptureOutput(maxJar), "--preset=max must produce bit-identical execution output");
    }

    private static void assertNoSplitMixConstants(ClassNode cn, String label) {
        for (var m : cn.methods) {
            for (var insn : m.instructions) {
                if (insn instanceof LdcInsnNode ldc && ldc.cst instanceof Long lv) {
                    assertNotEquals(0x9E3779B97F4A7C15L, lv, label + " must not emit textbook SplitMix64 gamma");
                    assertNotEquals(0xBF58476D1CE4E5B9L, lv, label + " must not emit textbook SplitMix64 mul1");
                    assertNotEquals(0x94D049BB133111EBL, lv, label + " must not emit textbook SplitMix64 mul2");
                }
            }
        }
    }

    private static String runMainCaptureOutput(Path jarPath) throws Exception {
        var entries = ObfuscatorTestHarness.readJarEntries(jarPath);
        var manifest = new java.util.jar.Manifest(new java.io.ByteArrayInputStream(entries.get("META-INF/MANIFEST.MF")));
        String mainClassName = manifest.getMainAttributes().getValue("Main-Class");

        try (var loader = new URLClassLoader(new URL[]{jarPath.toUri().toURL()}, ClassLoader.getPlatformClassLoader())) {
            var cls = Class.forName(mainClassName, true, loader);
            var main = cls.getDeclaredMethod("main", String[].class);
            main.invoke(null, (Object) new String[]{"arg1", "arg2"});
            for (var f : cls.getDeclaredFields()) {
                if (f.getType() == String.class) {
                    f.setAccessible(true);
                    Object v = f.get(null);
                    if (v instanceof String s && s.startsWith("v=")) {
                        return s;
                    }
                }
            }
            fail("Output field not populated on " + mainClassName);
            return "";
        }
    }
}
