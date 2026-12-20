package dev.kxwie.studios.kxwieguard.file.mapping;

import dev.kxwie.studios.kxwieguard.context.Context;
import dev.kxwie.studios.kxwieguard.file.Writer;
import dev.kxwie.studios.kxwieguard.log.Logger;
import org.objectweb.asm.Type;

import java.io.IOException;
import java.nio.file.Files;
import java.util.Comparator;
import java.util.stream.Collectors;

public class ProguardMappingExport implements Writer {
    private final Context context;

    public ProguardMappingExport(Context context) {
        this.context = context;
    }

    @Override
    public void write() throws IOException {
        var file = Context.getFromWorkspace("mappings/proguard.map");
        if (file.getParentFile() != null && !file.getParentFile().exists() && !file.getParentFile().mkdirs()) {
            Logger.error("Couldn't create mappings folder");
            return;
        }

        var sb = new StringBuilder();
        var sortedClasses = context.classes().stream()
                .sorted(Comparator.comparing(c -> c.originalName()))
                .toList();

        for (var clazz : sortedClasses) {
            sb.append(clazz.originalName().replace('/', '.'))
                    .append(" -> ")
                    .append(clazz.name().replace('/', '.'))
                    .append(":\n");

            for (var field : clazz.fields()) {
                var fieldType = Type.getType(field.originalDesc()).getClassName();
                sb.append("    ")
                        .append(fieldType)
                        .append(' ')
                        .append(field.originalName())
                        .append(" -> ")
                        .append(field.name())
                        .append('\n');
            }

            for (var method : clazz.methods()) {
                var methodType = Type.getMethodType(method.originalDesc());
                var retType = methodType.getReturnType().getClassName();
                var argList = java.util.Arrays.stream(methodType.getArgumentTypes())
                        .map(Type::getClassName)
                        .collect(Collectors.joining(","));

                sb.append("    ")
                        .append(retType)
                        .append(' ')
                        .append(method.originalName())
                        .append('(')
                        .append(argList)
                        .append(") -> ")
                        .append(method.name())
                        .append('\n');
            }
        }

        Files.writeString(file.toPath(), sb.toString());
    }
}
