package dev.kxwie.studios.kiwiguard.transform.impl.data;

import dev.kxwie.studios.kiwiguard.context.Context;
import dev.kxwie.studios.kiwiguard.exclude.Exclusions;
import dev.kxwie.studios.kiwiguard.transform.Transformer;
import dev.kxwie.studios.kiwiguard.tree.impl.JClass;
import dev.kxwie.studios.kiwiguard.tree.impl.JField;
import dev.kxwie.studios.kiwiguard.utils.InsnBuilder;


public class ConstantsFixTransformer extends Transformer {
  public ConstantsFixTransformer() {
    super("Fix Constants", "fixConstants");
  }

  @Override
  public void transform(Context context) {
    for (JClass clazz : context.classes()) {
      if (Exclusions.FIX_CONSTANTS.excluded(clazz)) {
        continue;
      }

      for (JField field : clazz.fields()) {
        if (field.value() == null) {
          continue;
        }

        if (field.isVirtual()) {
          continue;
        }

        if (Exclusions.FIX_CONSTANTS.excluded(field)) {
          continue;
        }

        
        InsnBuilder builder = new InsnBuilder()
            ._const(field.value())
            .field(PUTSTATIC, clazz.name(), field.name(), field.desc());
        clazz.findOrCreateClinit().insertSafe(builder.result());
        field.setValue(null);

        markChange();
      }
    }
  }
}
