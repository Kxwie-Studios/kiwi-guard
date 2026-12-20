package dev.kxwie.studios.kxwieguard;

import dev.kxwie.studios.kxwieguard.analysis.verify.BytecodeVerifier;
import dev.kxwie.studios.kxwieguard.context.Context;
import dev.kxwie.studios.kxwieguard.file.impl.ConfigLoader;
import dev.kxwie.studios.kxwieguard.file.impl.ConfigWriter;
import dev.kxwie.studios.kxwieguard.file.impl.exclusions.ExclusionLoader;
import dev.kxwie.studios.kxwieguard.file.impl.initOrder.ClassInitOrderLoader;
import dev.kxwie.studios.kxwieguard.file.impl.references.ReferenceLoader;
import dev.kxwie.studios.kxwieguard.file.mapping.MappingExport;
import dev.kxwie.studios.kxwieguard.file.mapping.ProguardMappingExport;
import dev.kxwie.studios.kxwieguard.log.Logger;

import java.io.IOException;

public class Main {
    private static final String configPrefix = "--config=";
    private static final String exclusionPrefix = "--exclusions=";
    private static final String initOrderPrefix = "--initOrder=";
    private static final String referencePrefix = "--references=";
    private static final String javaPathPrefix = "--javaPath=";
    private static final String seedPrefix = "--seed=";
    private static final String verifyFlag = "--verify";
    private static final String skipUpdateFlag = "--skipUpdateCheck";

    private static final String BAD_ARGS = """
            Usage: java -jar kxwieguard.jar --config=<file> [options]
            Config, exclusion, initOrder, and reference paths are resolved inside the `workspace/` directory.
            \t`--config=`          (Required) Path to config JSON inside workspace/
            \t`--exclusions=`      (Optional) Path to exclusions JSON inside workspace/
            \t`--initOrder=`       (Optional) Path to class init order JSON inside workspace/
            \t`--references=`      (Optional) Path to reference obfuscation targets JSON inside workspace/
            \t`--javaPath=`        (Optional) Custom JDK home directory for runtime library resolution
            \t`--seed=`            (Optional) Deterministic 64-bit RNG seed for reproducible builds
            \t`--verify`           (Optional) Run ASM bytecode verification on every exported class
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
        Long cliSeed = null;
        var cliVerify = false;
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
            else if (arg.startsWith(seedPrefix)) {
                try {
                    cliSeed = Long.parseLong(arg.substring(seedPrefix.length()));
                } catch (NumberFormatException e) {
                    Logger.error("Invalid --seed value: %s", arg.substring(seedPrefix.length()));
                    return 1;
                }
            } else if (arg.equals(verifyFlag))
                cliVerify = true;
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

        if (cliSeed != null)
            context.setSeed(cliSeed);

        if (cliVerify)
            context.setVerifyOutput(true);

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

        if (context.verifyOutput()) {
            try {
                Logger.info("Verifying exported JAR bytecode...");
                var verification = BytecodeVerifier.verify(context);
                if (!verification.ok()) {
                    for (var err : verification.errors()) {
                        Logger.error("Verification failure: %s", err);
                    }
                    Logger.error("Bytecode verification failed (%s error(s) across %s class(es)).",
                            verification.errors().size(), verification.checkedClasses());
                    return 1;
                }
                Logger.success("Verified %s class(es) with zero errors.", verification.checkedClasses());
            } catch (IOException e) {
                Logger.error("Error running bytecode verification: %s", e.getMessage());
                return 1;
            }
        }

        try {
            new ConfigWriter(context, configPath).write();
            new MappingExport(context).write();
            new ProguardMappingExport(context).write();
        } catch (IOException e) {
            Logger.error("An exception was thrown when saving configs: %s", e.getMessage());
            e.printStackTrace();
            return 1;
        }
        return 0;
    }
}
