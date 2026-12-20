package dev.kxwie.studios.kxwieguard.file.impl.references;

import com.google.gson.Gson;
import com.google.gson.JsonObject;
import dev.kxwie.studios.kxwieguard.context.Context;
import dev.kxwie.studios.kxwieguard.file.Loader;
import dev.kxwie.studios.kxwieguard.log.Logger;

public class ReferenceLoader implements Loader {
    public final Context context;
    private final String path;

    public ReferenceLoader(Context context, String path) {
        this.context = context;
        this.path = path;
    }

    @Override
    public void load() {
        var file = Context.getFromWorkspace(path);
        if(!file.exists())
            return;

        var configObject = new Gson().fromJson(Context.readWorkspaceString(path), JsonObject.class);
        if (configObject == null)
            return;

        if(configObject.has("methods")) {
            var methodObject = configObject.get("methods");
            if(!methodObject.isJsonArray()) {
                Logger.error("Method references are supposed to be an array, skipping method references.");
            } else {
                var methods = methodObject.getAsJsonArray();
                for(var elem : methods) {
                    context.referenceManager().addMethodCandidate(elem.getAsString());
                }
            }
        }

        if(configObject.has("fields")) {
            var fieldObject = configObject.get("fields");
            if(!fieldObject.isJsonArray()) {
                Logger.error("Field references are supposed to be an array, skipping field references.");
            } else {
                var fields = fieldObject.getAsJsonArray();
                for(var elem : fields) {
                    context.referenceManager().addFieldCandidate(elem.getAsString());
                }
            }
        }
    }
}
