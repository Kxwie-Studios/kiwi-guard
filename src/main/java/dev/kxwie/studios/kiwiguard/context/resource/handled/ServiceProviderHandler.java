package dev.kxwie.studios.kiwiguard.context.resource.handled;

import dev.kxwie.studios.kiwiguard.context.Context;
import dev.kxwie.studios.kiwiguard.context.resource.HandledResource;
import dev.kxwie.studios.kiwiguard.naming.Mappings;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.jar.JarOutputStream;
import java.util.zip.ZipEntry;

public class ServiceProviderHandler implements HandledResource {
    @Override
    public void handle(Context context, JarOutputStream jos, String name, byte[] bytes) throws IOException {
        var servicePrefix = "META-INF/services/";
        var serviceClass = name.substring(servicePrefix.length());
        var remappedService = Mappings.CLASS.retrieve(serviceClass.replace('.', '/')).value().replace('/', '.');
        var outName = servicePrefix + remappedService;

        var content = new String(bytes, StandardCharsets.UTF_8);
        var out = new StringBuilder();
        var lines = content.split("\\R", -1);
        for (int i = 0; i < lines.length; i++) {
            var line = lines[i];
            int commentIdx = line.indexOf('#');
            var codePart = (commentIdx >= 0 ? line.substring(0, commentIdx) : line).trim();
            var commentPart = commentIdx >= 0 ? line.substring(commentIdx) : "";
            if (!codePart.isEmpty()) {
                var remappedImpl = Mappings.CLASS.retrieve(codePart.replace('.', '/')).value().replace('/', '.');
                out.append(remappedImpl);
                if (!commentPart.isEmpty()) {
                    out.append(' ').append(commentPart);
                }
            } else {
                out.append(line);
            }
            if (i < lines.length - 1) {
                out.append('\n');
            }
        }

        jos.putNextEntry(new ZipEntry(outName));
        jos.write(out.toString().getBytes(StandardCharsets.UTF_8));
        jos.closeEntry();
    }
}
