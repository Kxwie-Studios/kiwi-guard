package dev.kxwie.studios.kiwiguard.file.impl;

import com.google.gson.GsonBuilder;
import com.google.gson.JsonObject;
import com.google.gson.JsonPrimitive;
import dev.kxwie.studios.kiwiguard.context.Context;
import dev.kxwie.studios.kiwiguard.file.Writer;
import dev.kxwie.studios.kiwiguard.log.Logger;
import dev.kxwie.studios.kiwiguard.transform.Transformer;
import dev.kxwie.studios.kiwiguard.transform.TransformerOrder;

import java.io.IOException;
import java.nio.file.Files;
import java.util.HashMap;

public class ConfigWriter implements Writer {
    private final String configPath;
    private final Context context;

    public ConfigWriter(Context context, String configPath) {
        this.context = context;
        this.configPath = configPath;
    }

    @Override
    public void write() throws IOException {
        var configFile = Context.getFromWorkspace(configPath);
        if (configFile.getParentFile() != null && !configFile.getParentFile().exists()) {
            configFile.getParentFile().mkdirs();
        }
        if(!configFile.exists() && !configFile.createNewFile())
            throw new IOException("Couldn't create config file " + configPath);

        var configObject = new JsonObject();
        var transformerJson = new JsonObject();

        configObject.add("in", new JsonPrimitive(context.in() != null ? context.in() : ""));
        configObject.add("out", new JsonPrimitive(context.out() != null ? context.out() : ""));
        configObject.add("libs", new JsonPrimitive(context.libs() != null ? context.libs() : ""));
        configObject.add("dictionary", new JsonPrimitive(context.dictionaryString()));
        configObject.add("computeFrames", new JsonPrimitive(context.doesComputeFrames()));
        configObject.add("watermark", new JsonPrimitive(context.watermark() != null ? context.watermark() : ""));
        configObject.add("aggressiveOverload", new JsonPrimitive(context.aggressiveOverload()));
        configObject.add("verifyOutput", new JsonPrimitive(context.verifyOutput()));
        configObject.add("autoProtectFrameworks", new JsonPrimitive(context.autoProtectFrameworks()));
        if (context.hasSeed()) {
            configObject.add("seed", new JsonPrimitive(context.seed()));
        }

        var activeByKey = new HashMap<String, Transformer>();
        for (var active : context.transformers()) {
            activeByKey.put(active.key(), active);
        }

        for(var template : TransformerOrder.createTransformers()) {
            var active = activeByKey.get(template.key());
            var source = active != null ? active : template;
            var transformerObject = new JsonObject();
            transformerObject.add("enabled", new JsonPrimitive(active != null));

            for(var setting : source.settings()) {
                var val = setting.value();
                if (val instanceof String s) {
                    transformerObject.add(setting.key(), new JsonPrimitive(s));
                } else if (val instanceof Integer i) {
                    transformerObject.add(setting.key(), new JsonPrimitive(i));
                } else if (val instanceof Boolean b) {
                    transformerObject.add(setting.key(), new JsonPrimitive(b));
                }
            }
            transformerJson.add(source.key(), transformerObject);
        }

        configObject.add("transformers", transformerJson);

        var str = new GsonBuilder()
                .disableHtmlEscaping()
                .setPrettyPrinting()
                .create()
                .toJson(configObject);

        Files.writeString(configFile.toPath(), str);
        Logger.success("Saved config successfully!");
    }
}
