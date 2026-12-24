package dev.kxwie.studios.kiwiguard.context.library;

import dev.kxwie.studios.kiwiguard.context.Context;
import dev.kxwie.studios.kiwiguard.log.Logger;
import dev.kxwie.studios.kiwiguard.tree.impl.JClass;
import dev.kxwie.studios.kiwiguard.utils.ClassUtils;

import java.io.ByteArrayInputStream;
import java.io.File;
import java.io.IOException;
import java.net.URI;
import java.nio.file.*;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Predicate;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;
import java.util.zip.ZipInputStream;

public class LibraryLoader {
    private static final Predicate<File> filter = f -> f.getName().endsWith(".jar") || f.getName().endsWith(".jmod");
    private final Context context;
    private String javaPath;
    private boolean lazyRuntimeEnabled;
    private final Set<String> runtimeMisses = new HashSet<>();

    public LibraryLoader(Context context, String javaPath) {
        this.context = context;
        this.javaPath = javaPath;
    }

    public void setJavaPath(String path) {
        this.javaPath = path;
    }

    public void loadLibraries(String path) {
        if(javaPath == null || javaPath.isBlank()) {
            loadJavaClasspath();
        } else {
            loadCustomJavaClasspath();
        }

        if (path == null || path.isBlank())
            return;

        var depDir = new File(path);
        if (!depDir.isDirectory())
            return;

        var jarFiles = listFiles(depDir);
        for (var jar : jarFiles) {
            parseJar(jar);
        }
    }

    private void loadCustomJavaClasspath() {
        var javaHome = Path.of(javaPath);
        if(!Files.exists(javaHome)) {
            Logger.warn("Couldn't find Java home (%s), falling back to runtime classpath", javaHome);
            loadJavaClasspath();
            return;
        }

        var jmods = javaHome.resolve("jmods");
        if(Files.isDirectory(jmods)) {
            Logger.info("Found Java 9+ classpath (%s), loading...", javaHome);

            var count = new AtomicInteger(0);
            try (var stream = Files.list(jmods)) {
                stream.filter(p -> p.toString().endsWith(".jmod"))
                        .forEach(e -> {
                            parseJar(e.toFile());
                            count.getAndIncrement();
                        });
            } catch (IOException e) {
                Logger.warn("Failed to list jmods in %s: %s", jmods, e.getMessage());
            }

            Logger.info("Loaded %s `.jmod` files from classpath", count.get());
            return;
        }

        var rtJar = javaHome.resolve("jre").resolve("lib").resolve("rt.jar");
        if (!Files.exists(rtJar))
            rtJar = javaHome.resolve("lib").resolve("rt.jar");

        if (Files.exists(rtJar)) {
            Logger.info("Found Java 8 `rt.jar` (%s), loading...", rtJar);
            parseJar(rtJar.toFile());
        } else {
            Logger.warn("Couldn't find Java 8 `rt.jar` (%s), falling back to runtime classpath", rtJar);
            loadJavaClasspath();
        }
    }

    private void loadJavaClasspath() {
        this.lazyRuntimeEnabled = true;
        this.runtimeMisses.clear();
        Logger.info("Enabled lazy runtime JDK class resolution (jrt:/).");
    }

    public JClass resolveRuntimeClass(String internalName) {
        if (!lazyRuntimeEnabled || internalName == null || internalName.isEmpty() || internalName.startsWith("["))
            return null;
        if (runtimeMisses.contains(internalName))
            return null;

        var resource = internalName + ".class";
        try (var in = ClassLoader.getPlatformClassLoader().getResourceAsStream(resource)) {
            if (in != null) {
                var node = new JClass(ClassUtils.readAsDependency(in));
                node.setLibrary();
                context.addLibrary(node);
                return node;
            }
        } catch (IOException ignored) {
        }

        try {
            var fs = getJRTFS();
            var packages = fs.getPath("/packages");
            int slash = internalName.lastIndexOf('/');
            if (slash > 0) {
                var pkg = internalName.substring(0, slash).replace('/', '.');
                var pkgDir = packages.resolve(pkg);
                if (Files.isDirectory(pkgDir)) {
                    try (var mods = Files.list(pkgDir)) {
                        for (var modLink : mods.toList()) {
                            var candidate = fs.getPath("/modules", modLink.getFileName().toString(), resource);
                            if (Files.isRegularFile(candidate)) {
                                try (var in = Files.newInputStream(candidate)) {
                                    var node = new JClass(ClassUtils.readAsDependency(in));
                                    node.setLibrary();
                                    context.addLibrary(node);
                                    return node;
                                }
                            }
                        }
                    }
                }
            }
        } catch (IOException ignored) {
        }

        runtimeMisses.add(internalName);
        return null;
    }

    public void parseJar(File path) {
        try (var zip = new ZipFile(path)) {
            for (var entry : Collections.list(zip.entries()))
                handleEntry(zip, entry);
        } catch (IOException e) {
            Logger.warn("Failed to parse library archive %s: %s", path, e.getMessage());
        }
    }

    private void handleEntry(ZipFile zip, ZipEntry entry) {
        var name = entry.getName();
        try (var in = zip.getInputStream(entry)) {
            if (name.endsWith(".class")) {
                var clazz = new JClass(ClassUtils.readAsDependency(in));
                clazz.setLibrary();
                context.addLibrary(clazz);
            } else if (name.endsWith(".jar")) {
                parseJar(in.readAllBytes());
            }
        } catch (IOException ignored) {
        }
    }

    public void parseJar(byte[] jarBytes) {
        try (var zis = new ZipInputStream(new ByteArrayInputStream(jarBytes))) {
            ZipEntry entry;
            while ((entry = zis.getNextEntry()) != null) {
                handleEntry(zis, entry);
                zis.closeEntry();
            }
        } catch (IOException e) {
            Logger.warn("Failed to parse embedded library jar: %s", e.getMessage());
        }
    }

    private void handleEntry(ZipInputStream zis, ZipEntry entry) {
        var name = entry.getName();
        if (name.endsWith(".jar")) {
            try {
                parseJar(zis.readAllBytes());
            } catch (IOException ignored) {
            }
            return;
        }
        if (!name.endsWith(".class"))
            return;

        try {
            var clazz = new JClass(ClassUtils.readAsDependency(zis));
            clazz.setLibrary();
            context.addLibrary(clazz);
        } catch (IOException ignored) {
        }
    }

    private FileSystem getJRTFS() throws IOException {
        var uri = URI.create("jrt:/");
        try {
            return FileSystems.getFileSystem(uri);
        } catch (FileSystemNotFoundException e) {
            return FileSystems.newFileSystem(uri, Collections.emptyMap());
        }
    }

    private static List<File> listFiles(File dir) {
        var ls = new ArrayList<File>();
        listFiles(dir, ls);
        return ls;
    }

    private static void listFiles(File dir, List<File> checked) {
        var files = dir.listFiles();
        if (files == null)
            return;

        for(var f : files) {
            if(f.isDirectory()) {
                listFiles(f, checked);
                continue;
            }

            if(!filter.test(f))
                continue;

            checked.add(f);
        }
    }
}
