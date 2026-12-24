package dev.kxwie.studios.kiwiguard.file.impl;

import com.google.gson.Gson;
import com.google.gson.JsonObject;
import dev.kxwie.studios.kiwiguard.context.Context;
import dev.kxwie.studios.kiwiguard.file.Loader;
import dev.kxwie.studios.kiwiguard.log.Logger;
import dev.kxwie.studios.kiwiguard.transform.Setting;
import dev.kxwie.studios.kiwiguard.transform.TransformerOrder;

public class ConfigLoader implements Loader {
    private final String configPath;
    private final Context context;

    public ConfigLoader(String configPath) {
        this.configPath = configPath;
        this.context = Context.newInstance();
    }

    @SuppressWarnings("unchecked")
    @Override
    public void load() {
        var file = Context.getFromWorkspace(configPath);
        if(!file.exists()) {
            Logger.error("Config file not found: %s", file.getPath());
            throw new IllegalArgumentException("Config file not found: " + file.getPath());
        }
        Logger.info("Loading config (%s)...", configPath);

        var configObject = new Gson().fromJson(Context.readWorkspaceString(configPath), JsonObject.class);
        if (configObject == null) {
            throw new IllegalArgumentException("Config file is empty or invalid JSON: " + configPath);
        }

        if (!configObject.has("in") || !configObject.has("out")) {
            throw new IllegalArgumentException("Config must specify both 'in' and 'out' JAR paths");
        }

        context.in(configObject.get("in").getAsString())
                .out(configObject.get("out").getAsString());

        if (configObject.has("libs") && !configObject.get("libs").isJsonNull())
            context.libs(configObject.get("libs").getAsString());

        if (configObject.has("dictionary") && !configObject.get("dictionary").isJsonNull())
            context.setDictionary(configObject.get("dictionary").getAsString());

        if (configObject.has("watermark") && !configObject.get("watermark").isJsonNull())
            context.setWatermark(configObject.get("watermark").getAsString());

        if (configObject.has("aggressiveOverload") && !configObject.get("aggressiveOverload").isJsonNull())
            context.setAggressiveOverload(configObject.get("aggressiveOverload").getAsBoolean());

        if (configObject.has("verifyOutput") && !configObject.get("verifyOutput").isJsonNull())
            context.setVerifyOutput(configObject.get("verifyOutput").getAsBoolean());

        if (configObject.has("autoProtectFrameworks") && !configObject.get("autoProtectFrameworks").isJsonNull())
            context.setAutoProtectFrameworks(configObject.get("autoProtectFrameworks").getAsBoolean());

        if (configObject.has("seed") && !configObject.get("seed").isJsonNull())
            context.setSeed(configObject.get("seed").getAsLong());

        if (!configObject.has("computeFrames") || configObject.get("computeFrames").getAsBoolean())
            context.computeFrames();

        if (!configObject.has("transformers") || !configObject.get("transformers").isJsonObject())
            return;

        var transformers = configObject.get("transformers").getAsJsonObject();
        for(var transformer : TransformerOrder.createTransformers()) {
            var e = transformers.get(transformer.key());
            if(e == null || !e.isJsonObject())
                continue;

            var obj = e.getAsJsonObject();
            var enabledElem = obj.get("enabled");
            var enabled = enabledElem != null && !enabledElem.isJsonNull() && enabledElem.getAsBoolean();
            if(enabled)
                context.transformers().add(transformer);

            for(var setting : transformer.settings()) {
                var settingObj = obj.get(setting.key());
                if(settingObj == null || settingObj.isJsonNull())
                    continue;

                var val = setting.value();
                if (val instanceof Boolean) {
                    ((Setting<Boolean>) setting).setValue(settingObj.getAsBoolean());
                } else if (val instanceof String) {
                    ((Setting<String>) setting).setValue(settingObj.getAsString());
                } else if (val instanceof Integer) {
                    ((Setting<Integer>) setting).setValue(settingObj.getAsInt());
                }
            }
        }
    }

    public Context result() {
        return context;
    }
}
