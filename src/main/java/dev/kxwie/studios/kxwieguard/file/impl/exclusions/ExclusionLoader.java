package dev.kxwie.studios.kxwieguard.file.impl.exclusions;

import com.google.gson.Gson;
import com.google.gson.JsonObject;
import dev.kxwie.studios.kxwieguard.context.Context;
import dev.kxwie.studios.kxwieguard.exclude.Exclusions;
import dev.kxwie.studios.kxwieguard.file.Loader;
import dev.kxwie.studios.kxwieguard.log.Logger;

public class ExclusionLoader implements Loader {
    private final String exclusionPath;

    public ExclusionLoader(String exclusionPath) {
        this.exclusionPath = exclusionPath;
    }

    @Override
    public void load() {
        var file = Context.getFromWorkspace(exclusionPath);
        if(!file.exists()) {
            Logger.warn("Couldn't find exclusions config. Running with no set exclusions.");
            return;
        }

        var configObject = new Gson().fromJson(Context.readWorkspaceString(exclusionPath), JsonObject.class);
        if (configObject == null)
            return;

        for(var elem : configObject.entrySet()) {
            var exclusion = Exclusions.fromKey(elem.getKey());
            if (exclusion == null) {
                Logger.warn("Unknown exclusion section `%s`, skipping.", elem.getKey());
                continue;
            }
            if (!elem.getValue().isJsonObject())
                continue;

            var exclusionObject = elem.getValue().getAsJsonObject();

            for(var type : exclusionObject.entrySet()) {
                if (!type.getValue().isJsonArray())
                    continue;

                var typeStr = type.getKey();
                var arr = type.getValue().getAsJsonArray();

                switch (typeStr) {
                    case "class" -> {
                        for(var e : arr) {
                            exclusion.addClass(e.getAsString());
                        }
                    }
                    case "field" -> {
                        for(var e : arr) {
                            exclusion.addField(e.getAsString());
                        }
                    }
                    case "method" -> {
                        for(var e : arr) {
                            exclusion.addMethod(e.getAsString());
                        }
                    }
                    default -> Logger.warn("Unknown exclusion target `%s` in `%s`, skipping.", typeStr, elem.getKey());
                }
            }
        }
    }
}
