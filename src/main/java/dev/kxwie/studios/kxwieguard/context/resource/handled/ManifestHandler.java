package dev.kxwie.studios.kxwieguard.context.resource.handled;

import dev.kxwie.studios.kxwieguard.context.Context;
import dev.kxwie.studios.kxwieguard.context.resource.HandledResource;
import dev.kxwie.studios.kxwieguard.naming.Mappings;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.util.jar.Attributes;
import java.util.jar.JarOutputStream;
import java.util.jar.Manifest;
import java.util.zip.ZipEntry;

public class ManifestHandler implements HandledResource {
    private static final String[] CLASS_ATTRIBUTES = {
            "Main-Class",
            "Premain-Class",
            "Agent-Class",
            "Launcher-Agent-Class"
    };

    @Override
    public void handle(Context context, JarOutputStream jos, String name, byte[] bytes) throws IOException {
        try {
            var is = new ByteArrayInputStream(bytes);
            var manifest = new Manifest(is);

            var attributes = manifest.getMainAttributes();
            for (var attrName : CLASS_ATTRIBUTES) {
                var value = attributes.getValue(attrName);
                if (value != null && !value.isBlank()) {
                    var newName = Mappings.CLASS.retrieve(value.trim().replace('.', '/')).value()
                            .replace('/', '.');
                    attributes.put(new Attributes.Name(attrName), newName);
                }
            }
            jos.putNextEntry(new ZipEntry(name));
            manifest.write(jos);
            jos.closeEntry();
        } catch (Exception e) {
            throw new RuntimeException("An error occurred trying to handle the manifest file.", e);
        }
    }
}
