package dev.kxwie.studios.kxwieguard;

import dev.kxwie.studios.kxwieguard.context.Context;
import dev.kxwie.studios.kxwieguard.transform.Transformer;
import org.objectweb.asm.ClassReader;
import org.objectweb.asm.util.CheckClassAdapter;

import javax.tools.JavaFileObject;
import javax.tools.SimpleJavaFileObject;
import javax.tools.StandardLocation;
import javax.tools.ToolProvider;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.PrintWriter;
import java.io.StringWriter;
import java.net.URI;
import java.net.URL;
import java.net.URLClassLoader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.jar.JarEntry;
import java.util.jar.JarFile;
import java.util.jar.JarOutputStream;

import static org.junit.jupiter.api.Assertions.assertTrue;

final class ObfuscatorTestHarness {
    private ObfuscatorTestHarness() {}

    static Path compileToJar(
            Path dir,
            String jarName,
            Map<String, String> javaSources,
            Map<String, byte[]> extraResources
    ) throws IOException {
        Path classesDir = Files.createDirectories(dir.resolve(jarName + "_classes"));
        var compiler = ToolProvider.getSystemJavaCompiler();
        assertTrue(compiler != null, "JDK compiler (javac) must be available to run tests");

        var diagnostics = new StringWriter();
        try (var fileManager = compiler.getStandardFileManager(null, null, StandardCharsets.UTF_8)) {
            fileManager.setLocation(StandardLocation.CLASS_OUTPUT, List.of(classesDir.toFile()));

            List<JavaFileObject> units = new ArrayList<>();
            for (var entry : javaSources.entrySet()) {
                units.add(new InMemorySource(entry.getKey(), entry.getValue()));
            }

            var task = compiler.getTask(
                    new PrintWriter(diagnostics),
                    fileManager,
                    null,
                    List.of("--release", "21", "-g"),
                    null,
                    units
            );
            boolean ok = Boolean.TRUE.equals(task.call());
            assertTrue(ok, "Fixture compilation failed:\n" + diagnostics);
        }

        Path jarPath = dir.resolve(jarName);
        try (var jos = new JarOutputStream(new FileOutputStream(jarPath.toFile()))) {
            if (extraResources != null && extraResources.containsKey("META-INF/MANIFEST.MF")) {
                jos.putNextEntry(new JarEntry("META-INF/MANIFEST.MF"));
                jos.write(extraResources.get("META-INF/MANIFEST.MF"));
                jos.closeEntry();
            }

            try (var walk = Files.walk(classesDir)) {
                var classFiles = walk.filter(Files::isRegularFile).toList();
                for (var file : classFiles) {
                    var rel = classesDir.relativize(file).toString().replace(File.separatorChar, '/');
                    jos.putNextEntry(new JarEntry(rel));
                    jos.write(Files.readAllBytes(file));
                    jos.closeEntry();
                }
            }

            if (extraResources != null) {
                for (var entry : extraResources.entrySet()) {
                    if ("META-INF/MANIFEST.MF".equals(entry.getKey()))
                        continue;
                    jos.putNextEntry(new JarEntry(entry.getKey()));
                    jos.write(entry.getValue());
                    jos.closeEntry();
                }
            }
        }
        return jarPath;
    }

    static Context obfuscate(
            Path inputJar,
            Path outputJar,
            boolean aggressiveOverload,
            boolean wildcardRefs,
            Transformer... transformers
    ) {
        Context.resetGlobalState();
        var ctx = Context.newInstance()
                .computeFrames()
                .in(inputJar.toString())
                .out(outputJar.toString())
                .setAggressiveOverload(aggressiveOverload)
                .setWatermark("KxwieGuard-Test");

        if (wildcardRefs) {
            ctx.referenceManager().addMethodCandidate("*");
            ctx.referenceManager().addFieldCandidate("*");
        }

        ctx.initialize()
                .transform(transformers)
                .exportJar();
        return ctx;
    }

    static void verifyJarBytecode(Path jarPath) throws IOException {
        try (var loader = new URLClassLoader(new URL[]{jarPath.toUri().toURL()}, ClassLoader.getPlatformClassLoader());
             var jar = new JarFile(jarPath.toFile())) {
            var entries = jar.entries();
            int verified = 0;
            while (entries.hasMoreElements()) {
                var entry = entries.nextElement();
                if (!entry.getName().endsWith(".class"))
                    continue;

                byte[] bytes;
                try (var is = jar.getInputStream(entry)) {
                    bytes = is.readAllBytes();
                }

                var sw = new StringWriter();
                var pw = new PrintWriter(sw);
                CheckClassAdapter.verify(new ClassReader(bytes), loader, false, pw);
                pw.flush();
                String output = sw.toString();
                if (!output.isEmpty()) {
                    var fullSw = new StringWriter();
                    var fullPw = new PrintWriter(fullSw);
                    CheckClassAdapter.verify(new ClassReader(bytes), loader, true, fullPw);
                    fullPw.flush();
                    assertTrue(false, "ASM verification failed for " + entry.getName() + ":\n" + output + "\n--- BYTECODE ---\n" + fullSw);
                }
                verified++;
            }
            assertTrue(verified > 0, "Expected at least one class in " + jarPath);
        }
    }

    static Object invokeStatic(Path jarPath, String className, String methodName) throws Exception {
        try (var loader = new URLClassLoader(new URL[]{jarPath.toUri().toURL()}, ClassLoader.getPlatformClassLoader())) {
            var clazz = Class.forName(className, true, loader);
            var method = clazz.getDeclaredMethod(methodName);
            method.setAccessible(true);
            return method.invoke(null);
        }
    }

    static Map<String, byte[]> readJarEntries(Path jarPath) throws IOException {
        var result = new LinkedHashMap<String, byte[]>();
        try (var jar = new JarFile(jarPath.toFile())) {
            var entries = jar.entries();
            while (entries.hasMoreElements()) {
                var entry = entries.nextElement();
                if (entry.isDirectory())
                    continue;
                try (var is = jar.getInputStream(entry)) {
                    var baos = new ByteArrayOutputStream();
                    is.transferTo(baos);
                    result.put(entry.getName(), baos.toByteArray());
                }
            }
        }
        return result;
    }

    private static final class InMemorySource extends SimpleJavaFileObject {
        private final String code;

        InMemorySource(String fqcn, String code) {
            super(URI.create("string:///" + fqcn.replace('.', '/') + Kind.SOURCE.extension), Kind.SOURCE);
            this.code = code;
        }

        @Override
        public CharSequence getCharContent(boolean ignoreEncodingErrors) {
            return code;
        }
    }
}
