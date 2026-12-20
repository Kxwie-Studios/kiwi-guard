package dev.kxwie.studios.kxwieguard.analysis.verify;

import dev.kxwie.studios.kxwieguard.context.Context;
import org.objectweb.asm.ClassReader;
import org.objectweb.asm.util.CheckClassAdapter;

import java.io.File;
import java.io.IOException;
import java.io.PrintWriter;
import java.io.StringWriter;
import java.net.URL;
import java.net.URLClassLoader;
import java.util.ArrayList;
import java.util.List;
import java.util.jar.JarFile;

public final class BytecodeVerifier {
    public record VerificationResult(int checkedClasses, List<String> errors) {
        public boolean ok() {
            return errors.isEmpty();
        }
    }

    private BytecodeVerifier() {}

    public static VerificationResult verify(Context context) throws IOException {
        return verify(new File(context.out()), context.libs() != null && !context.libs().isBlank() ? new File(context.libs()) : null);
    }

    public static VerificationResult verify(File outputJar, File libsDir) throws IOException {
        var urls = new ArrayList<URL>();
        urls.add(outputJar.toURI().toURL());
        if (libsDir != null && libsDir.isDirectory()) {
            collectLibJars(libsDir, urls);
        }

        var errors = new ArrayList<String>();
        int checked = 0;

        try (var loader = new URLClassLoader(urls.toArray(URL[]::new), ClassLoader.getPlatformClassLoader());
             var jar = new JarFile(outputJar)) {
            var entries = jar.entries();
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
                try {
                    CheckClassAdapter.verify(new ClassReader(bytes), loader, false, pw);
                } catch (Throwable t) {
                    errors.add(entry.getName() + ": " + t);
                    checked++;
                    continue;
                }
                pw.flush();
                var report = sw.toString().trim();
                if (!report.isEmpty()) {
                    errors.add(entry.getName() + ":\n" + report);
                }
                checked++;
            }
        }

        return new VerificationResult(checked, errors);
    }

    private static void collectLibJars(File dir, List<URL> urls) throws IOException {
        var files = dir.listFiles();
        if (files == null)
            return;
        for (var file : files) {
            if (file.isDirectory()) {
                collectLibJars(file, urls);
            } else if (file.getName().endsWith(".jar")) {
                urls.add(file.toURI().toURL());
            }
        }
    }
}
