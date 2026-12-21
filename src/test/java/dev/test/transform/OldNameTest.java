package dev.test.transform;

import dev.kxwie.studios.kiwiguard.context.Context;
import dev.kxwie.studios.kiwiguard.log.Logger;
import dev.kxwie.studios.kiwiguard.transform.Transformer;

public class OldNameTest extends Transformer {
    public OldNameTest() {
        super("Old Name Test", "oldNameTest");
    }

    @Override
    public void transform(Context context) {
        for(var clazz : context.classes()) {
            for(var method : clazz.methods()) {
                Logger.info(method.fullName());
                Logger.info("%s.%s%s", clazz.originalName(), method.originalName(), method.originalDesc());
                System.out.println();
            }
        }
    }
}
