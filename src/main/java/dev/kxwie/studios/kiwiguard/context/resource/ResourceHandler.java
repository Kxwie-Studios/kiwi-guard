package dev.kxwie.studios.kiwiguard.context.resource;

import dev.kxwie.studios.kiwiguard.context.Context;
import dev.kxwie.studios.kiwiguard.context.resource.handled.FabricModJsonHandler;
import dev.kxwie.studios.kiwiguard.context.resource.handled.ManifestHandler;
import dev.kxwie.studios.kiwiguard.context.resource.handled.QuiltModJsonHandler;
import dev.kxwie.studios.kiwiguard.context.resource.handled.ServiceProviderHandler;

import java.io.IOException;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;
import java.util.function.Supplier;
import java.util.jar.JarOutputStream;
import java.util.zip.ZipEntry;


public class ResourceHandler {
    private static final String MANIFEST_PATH = "META-INF/MANIFEST.MF";
    private final Context context;
    private final Map<String, byte[]> resources = new LinkedHashMap<>();

    private final Map<String, Supplier<HandledResource>> handledResources = Map.of(
            MANIFEST_PATH, ManifestHandler::new,
            "fabric.mod.json", FabricModJsonHandler::new,
            "quilt.mod.json", QuiltModJsonHandler::new
    );

    public ResourceHandler(Context context) {
        this.context = context;
    }

    public void handleManifestFirst(JarOutputStream jos) throws IOException {
        var bytes = resources.get(MANIFEST_PATH);
        if (bytes != null) {
            handledResources.get(MANIFEST_PATH).get().handle(context, jos, MANIFEST_PATH, bytes);
        }
    }

    public void handleRemaining(JarOutputStream jos) throws IOException {
        for (var resource : resources.entrySet()) {
            var name = resource.getKey();
            if (MANIFEST_PATH.equals(name) || isSignatureFile(name))
                continue;

            writeResource(jos, name, resource.getValue());
        }
    }

    public void handle(JarOutputStream jos) throws IOException {
        handleManifestFirst(jos);
        handleRemaining(jos);
    }

    private void writeResource(JarOutputStream jos, String name, byte[] bytes) throws IOException {
        var supplier = handledResources.get(name);
        if (supplier != null) {
            supplier.get().handle(context, jos, name, bytes);
            return;
        }

        if (name.startsWith("META-INF/services/") && !name.endsWith("/")) {
            new ServiceProviderHandler().handle(context, jos, name, bytes);
            return;
        }

        if (name.startsWith("META-INF/versions/") && name.endsWith(".class") && !name.endsWith("/module-info.class")) {
            writeMultiReleaseClass(jos, name, bytes);
            return;
        }

        jos.putNextEntry(new ZipEntry(name));
        jos.write(bytes);
        jos.closeEntry();
    }

    private void writeMultiReleaseClass(JarOutputStream jos, String name, byte[] bytes) throws IOException {
        if (bytes != null && bytes.length >= 10
                && (bytes[0] & 0xFF) == 0xCA && (bytes[1] & 0xFF) == 0xFE
                && (bytes[2] & 0xFF) == 0xBA && (bytes[3] & 0xFF) == 0xBE) {
            try {
                var reader = new org.objectweb.asm.ClassReader(bytes);
                var writer = new org.objectweb.asm.ClassWriter(0);
                var remapper = new dev.kxwie.studios.kiwiguard.context.asm.RemapperImpl();
                reader.accept(new org.objectweb.asm.commons.ClassRemapper(writer, remapper), 0);
                int afterVer = name.indexOf('/', "META-INF/versions/".length());
                String outName = name;
                if (afterVer > 0) {
                    String prefix = name.substring(0, afterVer + 1);
                    String origInternal = name.substring(afterVer + 1, name.length() - 6);
                    String mapped = remapper.map(origInternal);
                    if (mapped != null && !mapped.isEmpty()) {
                        outName = prefix + mapped + ".class";
                    }
                }
                jos.putNextEntry(new ZipEntry(outName));
                jos.write(writer.toByteArray());
                jos.closeEntry();
                return;
            } catch (Exception ignored) {
            }
        }
        jos.putNextEntry(new ZipEntry(name));
        jos.write(bytes);
        jos.closeEntry();
    }

    private static boolean isSignatureFile(String name) {
        var upper = name.toUpperCase(Locale.ROOT);
        return upper.startsWith("META-INF/")
                && (upper.endsWith(".SF") || upper.endsWith(".RSA") || upper.endsWith(".DSA") || upper.endsWith(".EC"));
    }

    public void add(String name, byte[] bytes) {
        resources.put(name, bytes);
    }

    public Map<String, byte[]> resources() {
        return resources;
    }
}
