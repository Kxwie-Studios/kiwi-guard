package dev.kxwie.studios.kxwieguard.context.resource.handled;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonObject;
import com.google.gson.JsonPrimitive;
import dev.kxwie.studios.kxwieguard.context.Context;
import dev.kxwie.studios.kxwieguard.context.resource.HandledResource;
import dev.kxwie.studios.kxwieguard.log.Logger;
import dev.kxwie.studios.kxwieguard.naming.Mappings;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.jar.JarOutputStream;
import java.util.zip.ZipEntry;

public class FabricModJsonHandler implements HandledResource {
    @Override
    public void handle(Context context, JarOutputStream jos, String name, byte[] bytes) throws IOException {
        var gson = new GsonBuilder().disableHtmlEscaping().setPrettyPrinting().create();
        var modJson = new Gson().fromJson(new String(bytes, StandardCharsets.UTF_8), JsonObject.class);

        if (modJson == null || !modJson.has("entrypoints") || !modJson.get("entrypoints").isJsonObject()) {
            Logger.warn("No entrypoints found in `%s`, preserving file unchanged", name);
            jos.putNextEntry(new ZipEntry(name));
            jos.write(bytes);
            jos.closeEntry();
            return;
        }

        var entrypoints = modJson.getAsJsonObject("entrypoints");
        for (var entry : entrypoints.entrySet()) {
            if (!entry.getValue().isJsonArray())
                continue;

            var entrypoint = entry.getValue().getAsJsonArray();
            for (int i = 0; i < entrypoint.size(); i++) {
                var elem = entrypoint.get(i);
                if (elem.isJsonPrimitive() && elem.getAsJsonPrimitive().isString()) {
                    entrypoint.set(i, new JsonPrimitive(remapEntrypoint(elem.getAsString())));
                } else if (elem.isJsonObject()) {
                    var obj = elem.getAsJsonObject();
                    if (obj.has("value") && obj.get("value").isJsonPrimitive() && obj.get("value").getAsJsonPrimitive().isString()) {
                        obj.addProperty("value", remapEntrypoint(obj.get("value").getAsString()));
                    }
                }
            }
        }

        jos.putNextEntry(new ZipEntry(name));
        jos.write(gson.toJson(modJson).getBytes(StandardCharsets.UTF_8));
        jos.closeEntry();
    }

    private static String remapEntrypoint(String raw) {
        int sep = raw.indexOf("::");
        var classPart = sep >= 0 ? raw.substring(0, sep) : raw;
        var memberPart = sep >= 0 ? raw.substring(sep) : "";
        var internal = classPart.replace('.', '/');
        var remapped = Mappings.CLASS.retrieve(internal).value().replace('/', '.');
        return remapped + memberPart;
    }
}
