package dev.kxwie.studios.kiwiguard;

import com.google.gson.Gson;
import com.google.gson.JsonObject;
import dev.kxwie.studios.kiwiguard.transform.Transformer;
import dev.kxwie.studios.kiwiguard.transform.TransformerOrder;
import dev.kxwie.studios.kiwiguard.transform.impl.data.ArithmeticObfuscationTransformer;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.objectweb.asm.ClassReader;
import org.objectweb.asm.tree.ClassNode;

import java.net.URL;
import java.net.URLClassLoader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.ServiceLoader;

import static org.junit.jupiter.api.Assertions.*;

class MinecraftModProtectionTest {

    @Test
    void protectsFabricMixinForgeAndSpiUnderFullPipeline(@TempDir Path tempDir) throws Exception {
        var sources = new LinkedHashMap<String, String>();

        sources.put("org.spongepowered.asm.mixin.Mixin", """
                package org.spongepowered.asm.mixin;
                import java.lang.annotation.*;
                @Retention(RetentionPolicy.CLASS)
                @Target(ElementType.TYPE)
                public @interface Mixin { Class<?>[] value() default {}; }
                """);

        sources.put("org.spongepowered.asm.mixin.Shadow", """
                package org.spongepowered.asm.mixin;
                import java.lang.annotation.*;
                @Retention(RetentionPolicy.CLASS)
                @Target({ElementType.FIELD, ElementType.METHOD})
                public @interface Shadow {}
                """);

        sources.put("org.spongepowered.asm.mixin.injection.Inject", """
                package org.spongepowered.asm.mixin.injection;
                import java.lang.annotation.*;
                @Retention(RetentionPolicy.CLASS)
                @Target(ElementType.METHOD)
                public @interface Inject { String method(); }
                """);

        sources.put("net.minecraftforge.fml.common.Mod", """
                package net.minecraftforge.fml.common;
                import java.lang.annotation.*;
                @Retention(RetentionPolicy.RUNTIME)
                @Target(ElementType.TYPE)
                public @interface Mod { String value(); }
                """);

        sources.put("net.minecraftforge.eventbus.api.SubscribeEvent", """
                package net.minecraftforge.eventbus.api;
                import java.lang.annotation.*;
                @Retention(RetentionPolicy.RUNTIME)
                @Target(ElementType.METHOD)
                public @interface SubscribeEvent {}
                """);

        sources.put("com.example.mod.spi.FeatureProvider", """
                package com.example.mod.spi;
                public interface FeatureProvider {
                    String compute(int a, int b);
                }
                """);

        sources.put("com.example.mod.spi.DefaultFeatureProvider", """
                package com.example.mod.spi;
                public class DefaultFeatureProvider implements FeatureProvider {
                    @Override
                    public String compute(int a, int b) {
                        int sum = (a + b) ^ (a - b);
                        int masked = (a | b) + (a & b);
                        return "spi:" + sum + ":" + masked;
                    }
                }
                """);

        sources.put("com.example.mod.FabricEntry", """
                package com.example.mod;
                public class FabricEntry {
                    public static int initialized = 0;

                    public void onInitialize() {
                        initialized = helperCalc(17, 25);
                    }

                    private int helperCalc(int x, int y) {
                        return ((x + y) ^ (x - y)) + (x & y);
                    }
                }
                """);

        sources.put("com.example.mod.mixin.PlayerTickMixin", """
                package com.example.mod.mixin;
                import org.spongepowered.asm.mixin.Mixin;
                import org.spongepowered.asm.mixin.Shadow;
                import org.spongepowered.asm.mixin.injection.Inject;

                @Mixin(Object.class)
                public abstract class PlayerTickMixin {
                    @Shadow
                    private int tickCounter;

                    @Inject(method = "tick")
                    private void onPlayerTick() {
                        tickCounter += 1;
                    }
                }
                """);

        sources.put("com.example.mod.ForgeModMain", """
                package com.example.mod;
                import net.minecraftforge.fml.common.Mod;
                import net.minecraftforge.eventbus.api.SubscribeEvent;

                @Mod("examplemod")
                public class ForgeModMain {
                    @SubscribeEvent
                    public static String onServerStart(int version) {
                        return "forge-ok-" + (version + 1);
                    }
                }
                """);

        var resources = new LinkedHashMap<String, byte[]>();
        resources.put("fabric.mod.json", """
                {
                  "schemaVersion": 1,
                  "id": "examplemod",
                  "entrypoints": {
                    "main": ["com.example.mod.FabricEntry"]
                  },
                  "mixins": ["examplemod.mixins.json"]
                }
                """.getBytes(StandardCharsets.UTF_8));
        resources.put("examplemod.mixins.json", """
                {
                  "required": true,
                  "package": "com.example.mod.mixin",
                  "mixins": ["PlayerTickMixin"]
                }
                """.getBytes(StandardCharsets.UTF_8));
        resources.put("META-INF/services/com.example.mod.spi.FeatureProvider",
                "com.example.mod.spi.DefaultFeatureProvider\n".getBytes(StandardCharsets.UTF_8));

        Path inputJar = ObfuscatorTestHarness.compileToJar(tempDir, "mcmod.jar", sources, resources);
        Path outputJar = tempDir.resolve("mcmod-obf.jar");

        ObfuscatorTestHarness.obfuscate(
                inputJar,
                outputJar,
                true,
                true,
                TransformerOrder.createTransformers().toArray(new Transformer[0])
        );

        ObfuscatorTestHarness.verifyJarBytecode(outputJar);

        var outEntries = ObfuscatorTestHarness.readJarEntries(outputJar);

        byte[] mixinBytes = outEntries.get("com/example/mod/mixin/PlayerTickMixin.class");
        assertNotNull(mixinBytes, "@Mixin class must not be renamed or trimmed");
        var mixinNode = new ClassNode();
        new ClassReader(mixinBytes).accept(mixinNode, 0);
        assertEquals(1, mixinNode.fields.size(), "@Mixin class must not have injected salt/decryptor fields");
        assertEquals("tickCounter", mixinNode.fields.get(0).name, "@Shadow field must keep exact name");
        assertTrue(mixinNode.methods.stream().anyMatch(m -> m.name.equals("onPlayerTick") && m.desc.equals("()V")),
                "@Inject method must keep exact name and descriptor");

        var fabricJson = new Gson().fromJson(
                new String(outEntries.get("fabric.mod.json"), StandardCharsets.UTF_8),
                JsonObject.class
        );
        String remappedEntry = fabricJson.getAsJsonObject("entrypoints")
                .getAsJsonArray("main")
                .get(0)
                .getAsString();
        assertNotEquals("com.example.mod.FabricEntry", remappedEntry, "Fabric entrypoint class should be remapped");

        String spiKey = outEntries.keySet().stream()
                .filter(k -> k.startsWith("META-INF/services/"))
                .findFirst()
                .orElseThrow();
        String serviceInterfaceName = spiKey.substring("META-INF/services/".length());

        try (var loader = new URLClassLoader(new URL[]{outputJar.toUri().toURL()}, ClassLoader.getPlatformClassLoader())) {
            var entryClass = Class.forName(remappedEntry, true, loader);
            var instance = entryClass.getDeclaredConstructor().newInstance();
            var onInit = entryClass.getDeclaredMethod("onInitialize");
            onInit.invoke(instance);

            boolean foundExpected = false;
            for (var f : entryClass.getDeclaredFields()) {
                if (f.getType() == int.class) {
                    f.setAccessible(true);
                    if (f.getInt(null) == (((17 + 25) ^ (17 - 25)) + (17 & 25))) {
                        foundExpected = true;
                    }
                }
            }
            assertTrue(foundExpected, "Fabric onInitialize() should compute exact obfuscated result");

            var serviceType = Class.forName(serviceInterfaceName, true, loader);
            var services = ServiceLoader.load(serviceType, loader);
            var provider = services.findFirst().orElseThrow();
            var computeMethod = serviceType.getDeclaredMethods()[0];
            Object spiResult = computeMethod.invoke(provider, 19, 7);
            assertEquals("spi:" + ((19 + 7) ^ (19 - 7)) + ":" + ((19 | 7) + (19 & 7)), spiResult);

            boolean forgeHandlerVerified = false;
            for (var entryName : outEntries.keySet()) {
                if (!entryName.endsWith(".class")) continue;
                var candidateName = entryName.substring(0, entryName.length() - 6).replace('/', '.');
                var cls = Class.forName(candidateName, false, loader);
                for (var m : cls.getDeclaredMethods()) {
                    if (m.getName().equals("onServerStart") && m.getParameterCount() == 1) {
                        m.setAccessible(true);
                        assertEquals("forge-ok-21", m.invoke(null, 20));
                        forgeHandlerVerified = true;
                    }
                }
            }
            assertTrue(forgeHandlerVerified, "@SubscribeEvent handler must remain intact and invocable");
        }
    }

    @Test
    void arithmeticMbaPassPreservesBitExactEdgeCases(@TempDir Path tempDir) throws Exception {
        var sources = Map.of("app.MathStress", """
                package app;
                public class MathStress {
                    public static long run() {
                        int[] vals = {0, 1, -1, 42, -1337, Integer.MAX_VALUE, Integer.MIN_VALUE, 0x55AA55AA};
                        long acc = 0L;
                        for (int a : vals) {
                            for (int b : vals) {
                                int add = a + b;
                                int sub = a - b;
                                int xor = a ^ b;
                                int and = a & b;
                                int or = a | b;
                                acc = (acc + (long) add) ^ ((long) sub - (long) xor);
                                acc = (acc + ((long) and ^ (long) or));
                            }
                        }
                        long[] lvals = {0L, 1L, -1L, Long.MAX_VALUE, Long.MIN_VALUE, 0x123456789ABCDEF0L};
                        for (long a : lvals) {
                            for (long b : lvals) {
                                acc = (acc + (a + b)) ^ (a - b) ^ (a ^ b) ^ (a & b) ^ (a | b);
                            }
                        }
                        return acc;
                    }
                }
                """);

        Path inputJar = ObfuscatorTestHarness.compileToJar(tempDir, "math.jar", sources, null);
        Object expected = ObfuscatorTestHarness.invokeStatic(inputJar, "app.MathStress", "run");

        Path outputJar = tempDir.resolve("math-mba.jar");
        var mba = new ArithmeticObfuscationTransformer();
        ObfuscatorTestHarness.obfuscate(inputJar, outputJar, false, false, mba);

        ObfuscatorTestHarness.verifyJarBytecode(outputJar);
        assertTrue(mba.changes() > 0, "ArithmeticObfuscationTransformer should rewrite arithmetic ops");
        Object actual = ObfuscatorTestHarness.invokeStatic(outputJar, "app.MathStress", "run");
        assertEquals(expected, actual, "MBA arithmetic rewrite must be bit-exact across MIN/MAX/negative edge cases");
    }

    @Test
    void directCliPresetInitAndVersionWorkEndToEnd(@TempDir Path tempDir) throws Exception {
        assertEquals(0, Main.run(new String[]{"--version"}));
        assertEquals(0, Main.run(new String[]{"--help"}));

        Path ws = tempDir.resolve("ws");
        dev.kxwie.studios.kiwiguard.context.Context.setWorkspaceDir(ws.toFile());
        try {
            assertEquals(0, Main.run(new String[]{"--init"}));
            assertTrue(java.nio.file.Files.isRegularFile(ws.resolve("config.json")));
            assertTrue(java.nio.file.Files.isRegularFile(ws.resolve("exclusions.json")));

            var sources = Map.of("demo.DirectEntry", """
                    package demo;
                    public final class DirectEntry {
                        public static int compute(int x, int y) {
                            int sum = (x + y) ^ (x - y);
                            return ("k:" + sum).length() + sum;
                        }
                    }
                    """);
            String manifest = "Manifest-Version: 1.0\nMain-Class: demo.DirectEntry\n\n";
            Path inJar = ObfuscatorTestHarness.compileToJar(
                    tempDir, "direct-in.jar", sources,
                    Map.of("META-INF/MANIFEST.MF", manifest.getBytes(java.nio.charset.StandardCharsets.UTF_8)));
            Path outJar = tempDir.resolve("direct-out.jar");

            int code = Main.run(new String[]{
                    "--in=" + inJar,
                    "--out=" + outJar,
                    "--preset=strong",
                    "--seed=424242",
                    "--verify",
                    "--skipUpdateCheck"
            });
            assertEquals(0, code, "Direct --in/--out CLI preset mode should succeed");
            assertTrue(java.nio.file.Files.isRegularFile(outJar));
            ObfuscatorTestHarness.verifyJarBytecode(outJar);
        } finally {
            dev.kxwie.studios.kiwiguard.context.Context.setWorkspaceDir(null);
        }
    }
}
