package dev.kxwie.studios.kiwiguard;

import dev.kxwie.studios.kiwiguard.analysis.verify.BytecodeVerifier;
import dev.kxwie.studios.kiwiguard.context.Context;
import dev.kxwie.studios.kiwiguard.file.impl.ConfigLoader;
import dev.kxwie.studios.kiwiguard.file.impl.ConfigWriter;
import dev.kxwie.studios.kiwiguard.file.impl.exclusions.ExclusionLoader;
import dev.kxwie.studios.kiwiguard.file.impl.initOrder.ClassInitOrderLoader;
import dev.kxwie.studios.kiwiguard.file.impl.references.ReferenceLoader;
import dev.kxwie.studios.kiwiguard.file.mapping.MappingExport;
import dev.kxwie.studios.kiwiguard.file.mapping.ProguardMappingExport;
import dev.kxwie.studios.kiwiguard.file.mapping.ProguardRetracer;
import dev.kxwie.studios.kiwiguard.log.Logger;
import dev.kxwie.studios.kiwiguard.transform.Setting;
import dev.kxwie.studios.kiwiguard.transform.TransformerOrder;

import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Locale;
import java.util.Set;

public class Main {
    private static final String configPrefix = "--config=";
    private static final String inPrefix = "--in=";
    private static final String outPrefix = "--out=";
    private static final String libsPrefix = "--libs=";
    private static final String presetPrefix = "--preset=";
    private static final String exclusionPrefix = "--exclusions=";
    private static final String initOrderPrefix = "--initOrder=";
    private static final String referencePrefix = "--references=";
    private static final String javaPathPrefix = "--javaPath=";
    private static final String seedPrefix = "--seed=";
    private static final String mapOutPrefix = "--mapOut=";
    private static final String retracePrefix = "--retrace=";
    private static final String tracePrefix = "--trace=";
    private static final String verifyFlag = "--verify";
    private static final String skipUpdateFlag = "--skipUpdateCheck";
    private static final String initFlag = "--init";

    private static final Set<String> STANDARD_PRESET = Set.of(
            "trim", "renameFields", "renameMethods", "renameClasses",
            "localNames", "lineNumbers", "classSalting", "fixConstants", "staticArrayShield", "integerEncrypt",
            "obfuscateNumbers", "encryptStrings", "obfuscateArithmetic",
            "obfuscateSwitches", "controlFlowFlatten", "controlFlowShuffle", "bogusJumps",
            "cleanDeadCode", "stripMetadata"
    );

    private static final Set<String> MOD_PRESET = Set.of(
            "renameFields", "renameMethods", "renameClasses",
            "localNames", "lineNumbers", "fixConstants", "staticArrayShield", "integerEncrypt",
            "obfuscateNumbers", "encryptStrings", "obfuscateArithmetic",
            "obfuscateSwitches", "controlFlowFlatten", "bogusJumps", "cleanDeadCode", "stripMetadata"
    );

    private static final String BAD_ARGS = """
            Usage:
              java -jar kiwi-guard.jar --config=<file> [options]
              java -jar kiwi-guard.jar --in=<in.jar> --out=<out.jar> [--preset=standard|strong|mod|max] [options]
              java -jar kiwi-guard.jar --retrace=<proguard.map> [--trace=<stacktrace.txt>]
              java -jar kiwi-guard.jar --init

            Options:
              --config=<file>     Config JSON resolved under workspace/
              --in=<jar>          Input JAR for direct CLI mode (no config JSON required)
              --out=<jar>         Output JAR for direct CLI mode
              --libs=<dir>        Optional library directory for direct CLI mode
              --preset=<name>     Direct mode preset: standard (default), strong, mod, or max
              --mapOut=<path>     Write ProGuard mapping to a custom file path
              --retrace=<map>     Deobfuscate a stack trace using a ProGuard mapping file
              --trace=<file>      Input stack trace file for --retrace (defaults to stdin)
              --init              Create default workspace/config.json and workspace/exclusions.json
              --exclusions=<file> Exclusions JSON resolved under workspace/
              --initOrder=<file>  Class init order JSON resolved under workspace/
              --references=<file> Reference obfuscation targets JSON resolved under workspace/
              --javaPath=<dir>    Custom JDK home directory for runtime library resolution
              --seed=<long>       Deterministic 64-bit RNG seed for reproducible builds
              --verify            Run ASM bytecode verification on every exported class
              --skipUpdateCheck   Skip checking GitHub for newer releases
              -V, --version       Print version
              -h, --help          Print help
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
        var cliIn = "";
        var cliOut = "";
        var cliLibs = "";
        var preset = "standard";
        var exclusionPath = "";
        var initOrderPath = "";
        var referencePath = "";
        var javaPath = "";
        var mapOutPath = "";
        var retraceMapPath = "";
        var traceFilePath = "";
        Long cliSeed = null;
        var cliVerify = false;
        var skipUpdateCheck = false;
        var initWorkspace = false;

        for (var arg : args) {
            if ("-h".equals(arg) || "--help".equals(arg)) {
                System.out.println(KiwiGuardInfo.versionText());
                System.out.println(BAD_ARGS);
                return 0;
            }
            if ("-V".equals(arg) || "--version".equals(arg)) {
                System.out.println(KiwiGuardInfo.versionText());
                return 0;
            }
            if (initFlag.equals(arg)) {
                initWorkspace = true;
            } else if (arg.startsWith(configPrefix)) {
                configPath = arg.substring(configPrefix.length());
            } else if (arg.startsWith(inPrefix)) {
                cliIn = arg.substring(inPrefix.length());
            } else if (arg.startsWith(outPrefix)) {
                cliOut = arg.substring(outPrefix.length());
            } else if (arg.startsWith(libsPrefix)) {
                cliLibs = arg.substring(libsPrefix.length());
            } else if (arg.startsWith(presetPrefix)) {
                preset = arg.substring(presetPrefix.length()).trim().toLowerCase(Locale.ROOT);
            } else if (arg.startsWith(exclusionPrefix)) {
                exclusionPath = arg.substring(exclusionPrefix.length());
            } else if (arg.startsWith(initOrderPrefix)) {
                initOrderPath = arg.substring(initOrderPrefix.length());
            } else if (arg.startsWith(referencePrefix)) {
                referencePath = arg.substring(referencePrefix.length());
            } else if (arg.startsWith(javaPathPrefix)) {
                javaPath = arg.substring(javaPathPrefix.length());
            } else if (arg.startsWith(mapOutPrefix)) {
                mapOutPath = arg.substring(mapOutPrefix.length());
            } else if (arg.startsWith(retracePrefix)) {
                retraceMapPath = arg.substring(retracePrefix.length());
            } else if (arg.startsWith(tracePrefix)) {
                traceFilePath = arg.substring(tracePrefix.length());
            } else if (arg.startsWith(seedPrefix)) {
                try {
                    cliSeed = Long.parseLong(arg.substring(seedPrefix.length()));
                } catch (NumberFormatException e) {
                    Logger.error("Invalid --seed value: %s", arg.substring(seedPrefix.length()));
                    return 1;
                }
            } else if (arg.equals(verifyFlag)) {
                cliVerify = true;
            } else if (arg.equals(skipUpdateFlag)) {
                skipUpdateCheck = true;
            } else {
                Logger.error("Unknown option: %s", arg);
                Logger.error(BAD_ARGS);
                return 1;
            }
        }

        if (initWorkspace) {
            return scaffoldWorkspace();
        }

        if (!retraceMapPath.isEmpty()) {
            return runRetrace(retraceMapPath, traceFilePath);
        }

        boolean directMode = configPath.isEmpty() && !cliIn.isEmpty() && !cliOut.isEmpty();
        if (configPath.isEmpty() && !directMode) {
            Logger.error(BAD_ARGS);
            return 1;
        }

        if (!skipUpdateCheck) {
            UpdateChecker.checkAndPrintUpdates();
        }

        Context.resetGlobalState();

        Context context;
        if (directMode) {
            context = buildPresetContext(cliIn, cliOut, cliLibs, preset);
            if (context == null) {
                Logger.error("Unknown --preset '%s' (expected standard, strong, mod, or max)", preset);
                return 1;
            }
        } else {
            var loader = new ConfigLoader(configPath);
            context = loader.result();
            loader.load();
        }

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

        if (context.failedClasses() > 0) {
            Logger.error("Aborting: %s class(es) failed to export.", context.failedClasses());
            return 1;
        }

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
            new MappingExport(context).write();
            new ProguardMappingExport(context, mapOutPath.isEmpty() ? null : new File(mapOutPath)).write();
        } catch (IOException e) {
            Logger.error("An exception was thrown when saving configs: %s", e.getMessage());
            e.printStackTrace();
            return 1;
        }
        return 0;
    }

    private static Context buildPresetContext(String inJar, String outJar, String libsDir, String preset) {
        if (!"standard".equals(preset) && !"strong".equals(preset) && !"mod".equals(preset) && !"max".equals(preset)) {
            return null;
        }
        boolean highTier = "strong".equals(preset) || "max".equals(preset);
        var ctx = Context.newInstance()
                .in(inJar)
                .out(outJar)
                .libs(libsDir)
                .computeFrames()
                .setAutoProtectFrameworks(true)
                .setAggressiveOverload(highTier);

        for (var transformer : TransformerOrder.createTransformers()) {
            boolean include = switch (preset) {
                case "max" -> true;
                case "strong" -> !"virtualize".equals(transformer.key());
                case "mod" -> MOD_PRESET.contains(transformer.key());
                default -> STANDARD_PRESET.contains(transformer.key());
            };
            if (include) {
                if (highTier && "referenceObfuscate".equals(transformer.key())) {
                    setBooleanSetting(transformer, "autoTargetInternal", true);
                }
                if (highTier && "obfuscateArithmetic".equals(transformer.key())) {
                    setIntSetting(transformer, "density", 1);
                }
                if (highTier && "integerEncrypt".equals(transformer.key())) {
                    setBooleanSetting(transformer, "encryptSmallInts", true);
                }
                if ("max".equals(preset) && "controlFlowFlatten".equals(transformer.key())) {
                    setIntSetting(transformer, "decoys", 8);
                }
                ctx.transformers().add(transformer);
            }
        }
        return ctx;
    }

    @SuppressWarnings("unchecked")
    private static void setBooleanSetting(dev.kxwie.studios.kiwiguard.transform.Transformer transformer, String key, boolean val) {
        for (var s : transformer.settings()) {
            if (s.key().equals(key) && s.value() instanceof Boolean) {
                ((Setting<Boolean>) s).setValue(val);
                return;
            }
        }
    }

    @SuppressWarnings("unchecked")
    private static void setIntSetting(dev.kxwie.studios.kiwiguard.transform.Transformer transformer, String key, int val) {
        for (var s : transformer.settings()) {
            if (s.key().equals(key) && s.value() instanceof Integer) {
                ((Setting<Integer>) s).setValue(val);
                return;
            }
        }
    }

    private static int runRetrace(String mapPath, String tracePath) {
        try {
            var retracer = ProguardRetracer.load(Path.of(mapPath));
            String input;
            if (tracePath != null && !tracePath.isEmpty()) {
                input = Files.readString(Path.of(tracePath), StandardCharsets.UTF_8);
            } else {
                input = new String(System.in.readAllBytes(), StandardCharsets.UTF_8);
            }
            System.out.print(retracer.retrace(input));
            return 0;
        } catch (IOException e) {
            Logger.error("Retrace failed: %s", e.getMessage());
            return 1;
        }
    }

    private static int scaffoldWorkspace() {
        try {
            var ctx = buildPresetContext("in.jar", "out.jar", "libs/", "standard")
                    .setVerifyOutput(true);
            new ConfigWriter(ctx, "config.json").write();

            var exclFile = Context.getFromWorkspace("exclusions.json");
            if (!exclFile.exists()) {
                Files.writeString(exclFile.toPath(), "{\n  \"global\": {\n    \"class\": []\n  }\n}\n");
            }
            Logger.success("Initialized workspace/config.json and workspace/exclusions.json");
            return 0;
        } catch (IOException e) {
            Logger.error("Failed to initialize workspace: %s", e.getMessage());
            return 1;
        }
    }
}
