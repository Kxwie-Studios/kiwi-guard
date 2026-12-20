package dev.kxwie.studios.kxwieguard;

import dev.kxwie.studios.kxwieguard.context.Context;
import dev.kxwie.studios.kxwieguard.file.impl.ConfigLoader;
import dev.kxwie.studios.kxwieguard.file.impl.ConfigWriter;
import dev.kxwie.studios.kxwieguard.file.impl.exclusions.ExclusionLoader;
import dev.kxwie.studios.kxwieguard.file.impl.initOrder.ClassInitOrderLoader;
import dev.kxwie.studios.kxwieguard.file.impl.references.ReferenceLoader;
import dev.kxwie.studios.kxwieguard.file.mapping.MappingExport;
import dev.kxwie.studios.kxwieguard.log.Logger;

import java.io.IOException;

public class Main {
    private static final String configPrefix = "--config=";
    private static final String exclusionPrefix = "--exclusions=";
    private static final String initOrderPrefix = "--initOrder=";
    private static final String referencePrefix = "--references=";
    private static final String javaPathPrefix = "--javaPath=";
    private static final String skipUpdateFlag = "--skipUpdateCheck";

    private static final String BAD_ARGS = """
            Usage: java -jar kxwieguard.jar --config=<file> [options]
            Config, exclusion, initOrder, and reference paths are resolved inside the `workspace/` directory.
            \t`--config=`          (Required) Path to config JSON inside workspace/
            \t`--exclusions=`      (Optional) Path to exclusions JSON inside workspace/
            \t`--initOrder=`       (Optional) Path to class init order JSON inside workspace/
            \t`--references=`      (Optional) Path to reference obfuscation targets JSON inside workspace/
            \t`--javaPath=`        (Optional) Custom JDK home directory for runtime library resolution
            \t`--skipUpdateCheck`  (Optional) Skip checking GitHub for newer releases
            """;

    public static void main(String[] args) {
        int code = run(args);
        if (code != 0) {
            System.exit(code);
        }
    }

    public static int run(String[] args) {
        if (args == null || args.length == 0) {
            Logger.error(BAD_ARGS);
            return 1;
        }

        var configPath = "";
        var exclusionPath = "";
        var initOrderPath = "";
        var referencePath = "";
        var javaPath = "";
        var skipUpdateCheck = false;
        for (var arg : args) {
            if (arg.startsWith(configPrefix))
                configPath = arg.substring(configPrefix.length());
            else if (arg.startsWith(exclusionPrefix))
                exclusionPath = arg.substring(exclusionPrefix.length());
            else if (arg.startsWith(initOrderPrefix))
                initOrderPath = arg.substring(initOrderPrefix.length());
            else if (arg.startsWith(referencePrefix))
                referencePath = arg.substring(referencePrefix.length());
            else if (arg.startsWith(javaPathPrefix))
                javaPath = arg.substring(javaPathPrefix.length());
            else if (arg.equals(skipUpdateFlag))
                skipUpdateCheck = true;
        }

        if (configPath.isEmpty()) {
            Logger.error(BAD_ARGS);
            return 1;
        }

        if (!skipUpdateCheck) {
            UpdateChecker.checkAndPrintUpdates();
        }

        Context.resetGlobalState();

        var loader = new ConfigLoader(configPath);
        var context = loader.result();
        loader.load();

        if (!exclusionPath.isEmpty())
            new ExclusionLoader(exclusionPath).load();

        if (!referencePath.isEmpty())
            new ReferenceLoader(context, referencePath).load();

        if (!javaPath.isEmpty())
            context.javaPath(javaPath);

        context.initialize();
        if (!initOrderPath.isEmpty())
            new ClassInitOrderLoader(context, initOrderPath).load();

        context.transform()
                .exportJar();

        try {
            new ConfigWriter(context, configPath).write();
            new MappingExport(context).write();
        } catch (IOException e) {
            Logger.error("An exception was thrown when saving configs: %s", e.getMessage());
            e.printStackTrace();
            return 1;
        }
        return 0;
    }
}
