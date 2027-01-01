package dev.kxwie.studios.kiwiguard.transform;

import dev.kxwie.studios.kiwiguard.transform.impl.data.ArithmeticObfuscationTransformer;
import dev.kxwie.studios.kiwiguard.transform.impl.data.ConstantsFixTransformer;
import dev.kxwie.studios.kiwiguard.transform.impl.data.NumberObfuscationTransformer;
import dev.kxwie.studios.kiwiguard.transform.impl.data.StaticArrayShieldTransformer;
import dev.kxwie.studios.kiwiguard.transform.impl.data.ints.IntegerEncryptTransformer;
import dev.kxwie.studios.kiwiguard.transform.impl.data.strings.StringEncryptTransformer;
import dev.kxwie.studios.kiwiguard.transform.impl.dynamic.ReferenceObfuscationTransformer;
import dev.kxwie.studios.kiwiguard.transform.impl.flow.BogusJumpTransformer;
import dev.kxwie.studios.kiwiguard.transform.impl.flow.ControlFlowFlatteningTransformer;
import dev.kxwie.studios.kiwiguard.transform.impl.flow.ControlFlowShufflingTransformer;
import dev.kxwie.studios.kiwiguard.transform.impl.flow.ExceptionFlowTransformer;
import dev.kxwie.studios.kiwiguard.transform.impl.flow.SwitchObfuscationTransformer;
import dev.kxwie.studios.kiwiguard.transform.impl.optimize.DeadCodeCleanTransformer;
import dev.kxwie.studios.kiwiguard.transform.impl.optimize.TrimTransformer;
import dev.kxwie.studios.kiwiguard.transform.impl.rename.ClassRenameTransformer;
import dev.kxwie.studios.kiwiguard.transform.impl.rename.FieldRenameTransformer;
import dev.kxwie.studios.kiwiguard.transform.impl.rename.MethodMergeTransformer;
import dev.kxwie.studios.kiwiguard.transform.impl.rename.MethodParameterObfuscationTransformer;
import dev.kxwie.studios.kiwiguard.transform.impl.rename.MethodRenameTransformer;
import dev.kxwie.studios.kiwiguard.transform.impl.salt.ClassSaltTransformer;
import dev.kxwie.studios.kiwiguard.transform.impl.salt.MethodSaltTransformer;
import dev.kxwie.studios.kiwiguard.transform.impl.security.AntiAgentTransformer;
import dev.kxwie.studios.kiwiguard.transform.impl.strip.LineNumberTransformer;
import dev.kxwie.studios.kiwiguard.transform.impl.strip.LocalVariableNameTransformer;
import dev.kxwie.studios.kiwiguard.transform.impl.strip.MetadataStripTransformer;
import dev.kxwie.studios.kiwiguard.transform.impl.vm.BytecodeVirtualizerTransformer;

import java.util.Comparator;
import java.util.List;
import java.util.function.Supplier;

public final class TransformerOrder {

    private static final List<Supplier<Transformer>> factories = List.of(
            TrimTransformer::new,

            FieldRenameTransformer::new,
            MethodRenameTransformer::new,
            ClassRenameTransformer::new,

            LocalVariableNameTransformer::new,
            LineNumberTransformer::new,
            MethodMergeTransformer::new,
            MethodSaltTransformer::new,
            ClassSaltTransformer::new,

            MethodParameterObfuscationTransformer::new,

            ConstantsFixTransformer::new,
            StaticArrayShieldTransformer::new,
            IntegerEncryptTransformer::new,
            NumberObfuscationTransformer::new,
            StringEncryptTransformer::new,
            ReferenceObfuscationTransformer::new,

            BytecodeVirtualizerTransformer::new,

            BogusJumpTransformer::new,
            ArithmeticObfuscationTransformer::new,

            SwitchObfuscationTransformer::new,
            ControlFlowFlatteningTransformer::new,
            ControlFlowShufflingTransformer::new,
            ExceptionFlowTransformer::new,
            AntiAgentTransformer::new,
            DeadCodeCleanTransformer::new,
            MetadataStripTransformer::new
    );

    private static final List<Transformer> transformers = createTransformers();

    public static List<Transformer> createTransformers() {
        return factories.stream().map(Supplier::get).toList();
    }

    @SuppressWarnings("unchecked")
    public <T> T get(Class<Transformer> clazz) {
        return (T) transformers.stream()
                .filter(clazz::isInstance)
                .findFirst().orElse(null);
    }

    public List<Transformer> sorted(List<Transformer> list) {
        var orderKeys = transformers.stream().map(Transformer::key).toList();
        list.sort(Comparator.comparingInt(t -> orderKeys.indexOf(t.key())));
        return list;
    }

    public static List<Transformer> transformers() {
        return transformers;
    }
}
