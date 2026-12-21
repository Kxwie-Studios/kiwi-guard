package dev.kxwie.studios.kiwiguard.file.impl.initOrder;

import com.google.gson.Gson;
import com.google.gson.JsonArray;
import dev.kxwie.studios.kiwiguard.context.Context;
import dev.kxwie.studios.kiwiguard.file.Loader;

public class ClassInitOrderLoader implements Loader {
    private final Context context;
    private final String orderPath;

    public ClassInitOrderLoader(Context context, String orderPath) {
        this.context = context;
        this.orderPath = orderPath;
    }

    @Override
    public void load() {
        var file = Context.getFromWorkspace(orderPath);
        if(!file.exists())
            return;

        var pairs = new Gson().fromJson(Context.readWorkspaceString(orderPath), JsonArray.class);
        for(var elem : pairs) {
            var arr = elem.getAsJsonArray();
            if(arr.size() != 2) 
                continue;

            context.initOrder().add(
                    arr.get(0).getAsString(),
                    arr.get(1).getAsString()
            );
        }
    }
}
