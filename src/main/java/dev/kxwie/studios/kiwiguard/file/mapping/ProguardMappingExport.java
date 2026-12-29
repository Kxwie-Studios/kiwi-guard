package dev.kxwie.studios.kiwiguard.file.mapping;

import dev.kxwie.studios.kiwiguard.context.Context;
import dev.kxwie.studios.kiwiguard.file.Writer;
import dev.kxwie.studios.kiwiguard.log.Logger;
import org.objectweb.asm.Type;

import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.util.Comparator;
import java.util.stream.Collectors;

public class ProguardMappingExport implements Writer {
    private final Context context;
    private final File customOut;

    public ProguardMappingExport(Context context) {
        this(context, null);
    }

    public ProguardMappingExport(Context context, File customOut) {
        this.context = context;
        this.customOut = customOut;
    }

    @Override
    public void write() throws IOException {
        var file = customOut != null ? customOut : Context.getFromWorkspace("mappings/proguard.map");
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

                int origStart = method.originalMinLine();
                int origEnd = method.originalMaxLine();
                int curStart = method.currentMinLine();
                int curEnd = method.currentMaxLine();

                sb.append("    ");
                if (curStart > 0 && curEnd >= curStart) {
                    sb.append(curStart).append(':').append(curEnd).append(':');
                } else if (origStart > 0 && origEnd >= origStart) {
                    sb.append(origStart).append(':').append(origEnd).append(':');
                }
                sb.append(retType)
                        .append(' ')
                        .append(method.originalName())
                        .append('(')
                        .append(argList)
                        .append(')');
                if (curStart > 0 && origStart > 0 && (curStart != origStart || curEnd != origEnd)) {
                    sb.append(':').append(origStart).append(':').append(origEnd);
                }
                sb.append(" -> ")
                        .append(method.name())
                        .append('\n');
            }
        }

        Files.writeString(file.toPath(), sb.toString());
    }
}
