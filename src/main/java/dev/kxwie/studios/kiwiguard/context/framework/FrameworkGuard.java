package dev.kxwie.studios.kiwiguard.context.framework;

import com.google.gson.Gson;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import dev.kxwie.studios.kiwiguard.context.Context;
import dev.kxwie.studios.kiwiguard.exclude.Exclusions;
import dev.kxwie.studios.kiwiguard.log.Logger;
import dev.kxwie.studios.kiwiguard.tree.impl.JClass;
import dev.kxwie.studios.kiwiguard.tree.impl.JField;
import dev.kxwie.studios.kiwiguard.tree.impl.JMethod;
import dev.kxwie.studios.kiwiguard.utils.MemberUtils;

import java.io.ByteArrayInputStream;
import java.nio.charset.StandardCharsets;
import java.util.HashSet;
import java.util.Set;
import java.util.jar.Manifest;

public final class FrameworkGuard {
    private static final String MIXIN_ANNOTATION = "org/spongepowered/asm/mixin/Mixin";

    private static final Set<String> MIXIN_MEMBER_ANNOTATIONS = Set.of(
            "org/spongepowered/asm/mixin/Shadow",
            "org/spongepowered/asm/mixin/Overwrite",
            "org/spongepowered/asm/mixin/Unique",
            "org/spongepowered/asm/mixin/injection/Inject",
            "org/spongepowered/asm/mixin/injection/Redirect",
            "org/spongepowered/asm/mixin/injection/ModifyArg",
            "org/spongepowered/asm/mixin/injection/ModifyArgs",
            "org/spongepowered/asm/mixin/injection/ModifyVariable",
            "org/spongepowered/asm/mixin/injection/ModifyConstant",
            "org/spongepowered/asm/mixin/gen/Accessor",
            "org/spongepowered/asm/mixin/gen/Invoker",
            "com/llamalad7/mixinextras/injector/ModifyExpressionValue",
            "com/llamalad7/mixinextras/injector/ModifyReturnValue",
            "com/llamalad7/mixinextras/injector/wrapoperation/WrapOperation",
            "com/llamalad7/mixinextras/injector/v2/WrapWithCondition"
    );

    private static final Set<String> MOD_CLASS_ANNOTATIONS = Set.of(
            "net/minecraftforge/fml/common/Mod",
            "net/neoforged/fml/common/Mod",
            "net/minecraftforge/fml/common/Mod$EventBusSubscriber",
            "net/neoforged/fml/common/EventBusSubscriber"
    );

    private static final Set<String> MOD_METHOD_ANNOTATIONS = Set.of(
            "net/minecraftforge/eventbus/api/SubscribeEvent",
            "net/neoforged/bus/api/SubscribeEvent"
    );

    private static final Set<String> FABRIC_ENTRYPOINT_METHODS = Set.of(
            "onInitialize()V",
            "onInitializeClient()V",
            "onInitializeServer()V",
            "onPreLaunch()V",
            "onInitialize(Lorg/quiltmc/loader/api/ModContainer;)V",
            "onInitializeClient(Lorg/quiltmc/loader/api/ModContainer;)V",
            "onInitializeServer(Lorg/quiltmc/loader/api/ModContainer;)V"
    );

    private static final String[] MANIFEST_CLASS_ATTRS = {
            "Main-Class",
            "Premain-Class",
            "Agent-Class",
            "Launcher-Agent-Class"
    };

    private FrameworkGuard() {
    }

    public static void apply(Context context) {
        if (!context.autoProtectFrameworks()) {
            return;
        }

        int protectedClasses = 0;
        int protectedMembers = 0;

        var mixinConfigs = new HashSet<String>();
        var resources = context.resourceHandler().resources();

        var manifestBytes = resources.get("META-INF/MANIFEST.MF");
        if (manifestBytes != null) {
            protectedClasses += protectManifestEntries(manifestBytes, mixinConfigs);
        }

        for (var entry : resources.entrySet()) {
            var name = entry.getKey();
            if (name.startsWith("META-INF/services/") && !name.endsWith("/")) {
                protectedClasses += protectServiceProviders(context, name, entry.getValue());
            } else if (name.endsWith("mixins.json")) {
                mixinConfigs.add(name);
            } else if (name.equals("META-INF/mods.toml") || name.equals("META-INF/neoforge.mods.toml")) {
                collectTomlMixinConfigs(entry.getValue(), mixinConfigs);
            } else if (name.equals("plugin.yml") || name.equals("paper-plugin.yml")) {
                protectedClasses += protectBukkitPluginYml(entry.getValue());
            } else if (name.startsWith("META-INF/versions/") && name.endsWith(".class") && !name.endsWith("/module-info.class")) {
                protectedClasses += protectMultiReleaseClass(name, entry.getValue());
            }
        }

        var fabricBytes = resources.get("fabric.mod.json");
        if (fabricBytes != null) {
            protectedClasses += protectFabricMod(context, fabricBytes, mixinConfigs);
        }

        var quiltBytes = resources.get("quilt.mod.json");
        if (quiltBytes != null) {
            protectedClasses += protectQuiltMod(context, quiltBytes, mixinConfigs);
        }

        for (var configName : mixinConfigs) {
            var bytes = resources.get(configName);
            if (bytes != null) {
                protectedClasses += protectMixinConfig(bytes);
            }
        }

        for (var clazz : context.classes()) {
            if (clazz.isAnnotatedBy(MIXIN_ANNOTATION)) {
                protectMixinClass(clazz.originalName());
                protectedClasses++;
                continue;
            }

            if (clazz.originalName().startsWith("dev/kxwie/studios/kiwinative/loader/")
                    || clazz.originalName().startsWith("dev/kxwie/studios/kiwinative/rt_")) {
                protectMixinPattern(clazz.originalName());
                protectedClasses++;
                continue;
            }

            for (var ann : MOD_CLASS_ANNOTATIONS) {
                if (clazz.isAnnotatedBy(ann)) {
                    Exclusions.TRIM.addClass(clazz.originalName());
                    protectedClasses++;
                    break;
                }
            }

            boolean hasNativeMethod = false;
            for (var method : clazz.methods()) {
                if (method.isNative()) {
                    hasNativeMethod = true;
                    protectMethodSignature(clazz.originalName() + "." + method.simpleOriginalName());
                    protectedMembers++;
                }
            }
            if (hasNativeMethod) {
                Exclusions.TRIM.addClass(clazz.originalName());
                Exclusions.RENAME_CLASS.addClass(clazz.originalName());
                protectedClasses++;
            }

            for (var field : clazz.fields()) {
                if (hasAnyAnnotation(field, MIXIN_MEMBER_ANNOTATIONS)) {
                    var pattern = clazz.originalName() + "." + field.simpleOriginalName();
                    Exclusions.TRIM.addField(pattern);
                    Exclusions.RENAME_FIELD.addField(pattern);
                    Exclusions.STRIP_METADATA.addField(pattern);
                    protectedMembers++;
                }
            }

            for (var method : clazz.methods()) {
                boolean isMixinMember = hasAnyAnnotation(method, MIXIN_MEMBER_ANNOTATIONS);
                boolean isModEvent = hasAnyAnnotation(method, MOD_METHOD_ANNOTATIONS);
                if (isMixinMember || isModEvent) {
                    protectMethodSignature(clazz.originalName() + "." + method.simpleOriginalName());
                    protectedMembers++;
                }
            }
        }

        if (protectedClasses > 0 || protectedMembers > 0) {
            Logger.info("FrameworkGuard protected %s class rule(s) and %s member rule(s).",
                    protectedClasses, protectedMembers);
        }
    }

    private static int protectManifestEntries(byte[] bytes, Set<String> mixinConfigs) {
        int count = 0;
        try {
            var manifest = new Manifest(new ByteArrayInputStream(bytes));
            var attrs = manifest.getMainAttributes();
            for (var attr : MANIFEST_CLASS_ATTRS) {
                var val = attrs.getValue(attr);
                if (val != null && !val.isBlank()) {
                    var internal = val.trim().replace('.', '/');
                    Exclusions.TRIM.addClass(internal);
                    if ("Premain-Class".equals(attr)) {
                        protectMethodSignature(internal + ".premain(Ljava/lang/String;Ljava/lang/instrument/Instrumentation;)V");
                        protectMethodSignature(internal + ".premain(Ljava/lang/String;)V");
                    } else if ("Agent-Class".equals(attr) || "Launcher-Agent-Class".equals(attr)) {
                        protectMethodSignature(internal + ".agentmain(Ljava/lang/String;Ljava/lang/instrument/Instrumentation;)V");
                        protectMethodSignature(internal + ".agentmain(Ljava/lang/String;)V");
                    }
                    count++;
                }
            }
            var mixinAttr = attrs.getValue("MixinConfigs");
            if (mixinAttr != null && !mixinAttr.isBlank()) {
                for (var part : mixinAttr.split(",")) {
                    var cfg = part.trim();
                    if (!cfg.isEmpty())
                        mixinConfigs.add(cfg);
                }
            }
        } catch (Exception ignored) {
        }
        return count;
    }

    private static int protectServiceProviders(Context context, String resourceName, byte[] bytes) {
        int count = 0;
        var serviceInterface = resourceName.substring("META-INF/services/".length()).trim().replace('.', '/');
        if (!serviceInterface.isEmpty()) {
            Exclusions.TRIM.addClass(serviceInterface);
            Exclusions.RENAME_METHOD.addClass(serviceInterface);
            Exclusions.METHOD_SALTING.addClass(serviceInterface);
            Exclusions.PARAMETER_OBFUSCATE.addClass(serviceInterface);
            count++;
        }

        var text = new String(bytes, StandardCharsets.UTF_8);
        for (var rawLine : text.split("\\R")) {
            int commentIdx = rawLine.indexOf('#');
            var line = (commentIdx >= 0 ? rawLine.substring(0, commentIdx) : rawLine).trim();
            if (line.isEmpty())
                continue;
            var internal = line.replace('.', '/');
            Exclusions.TRIM.addClass(internal);
            if (context.hasJarClass(internal)) {
                var provClass = context.forName(internal);
                for (var m : provClass.methods()) {
                    if (m.isStatic() && m.originalName().equals("provider") && m.originalDesc().startsWith("()L")) {
                        protectMethodSignature(internal + "." + m.simpleOriginalName());
                    }
                }
            }
            count++;
        }
        return count;
    }

    private static void collectTomlMixinConfigs(byte[] bytes, Set<String> mixinConfigs) {
        var text = new String(bytes, StandardCharsets.UTF_8);
        boolean inMixinsBlock = false;
        for (var rawLine : text.split("\\R")) {
            int comment = rawLine.indexOf('#');
            var line = (comment >= 0 ? rawLine.substring(0, comment) : rawLine).trim();
            if (line.isEmpty())
                continue;
            if (line.startsWith("[")) {
                inMixinsBlock = line.equals("[[mixins]]");
                continue;
            }
            if (inMixinsBlock && line.startsWith("config")) {
                int eq = line.indexOf('=');
                if (eq > 0) {
                    var val = line.substring(eq + 1).trim();
                    if ((val.startsWith("\"") && val.endsWith("\"")) || (val.startsWith("'") && val.endsWith("'"))) {
                        val = val.substring(1, val.length() - 1).trim();
                    }
                    if (!val.isEmpty())
                        mixinConfigs.add(val);
                }
            }
        }
    }

    private static int protectQuiltMod(Context context, byte[] bytes, Set<String> mixinConfigs) {
        int count = 0;
        try {
            var root = new Gson().fromJson(new String(bytes, StandardCharsets.UTF_8), JsonObject.class);
            if (root == null)
                return 0;

            if (root.has("mixin")) {
                var m = root.get("mixin");
                if (m.isJsonPrimitive() && m.getAsJsonPrimitive().isString()) {
                    mixinConfigs.add(m.getAsString());
                } else if (m.isJsonArray()) {
                    for (var elem : m.getAsJsonArray()) {
                        if (elem.isJsonPrimitive() && elem.getAsJsonPrimitive().isString())
                            mixinConfigs.add(elem.getAsString());
                    }
                }
            }

            if (root.has("quilt_loader") && root.get("quilt_loader").isJsonObject()) {
                var ql = root.getAsJsonObject("quilt_loader");
                if (ql.has("entrypoints") && ql.get("entrypoints").isJsonObject()) {
                    for (var entry : ql.getAsJsonObject("entrypoints").entrySet()) {
                        if (!entry.getValue().isJsonArray())
                            continue;
                        for (var elem : entry.getValue().getAsJsonArray()) {
                            String raw = extractEntrypointString(elem);
                            if (raw != null && !raw.isBlank())
                                count += protectFabricEntrypoint(context, raw);
                        }
                    }
                }
            }
        } catch (Exception e) {
            Logger.warn("FrameworkGuard skipped malformed quilt.mod.json: %s", e.getMessage());
        }
        return count;
    }

    private static int protectFabricMod(Context context, byte[] bytes, Set<String> mixinConfigs) {
        int count = 0;
        try {
            var root = new Gson().fromJson(new String(bytes, StandardCharsets.UTF_8), JsonObject.class);
            if (root == null)
                return 0;

            if (root.has("mixins") && root.get("mixins").isJsonArray()) {
                for (var elem : root.getAsJsonArray("mixins")) {
                    if (elem.isJsonPrimitive() && elem.getAsJsonPrimitive().isString()) {
                        mixinConfigs.add(elem.getAsString());
                    } else if (elem.isJsonObject()) {
                        var cfg = elem.getAsJsonObject().get("config");
                        if (cfg != null && cfg.isJsonPrimitive() && cfg.getAsJsonPrimitive().isString()) {
                            mixinConfigs.add(cfg.getAsString());
                        }
                    }
                }
            }

            if (root.has("entrypoints") && root.get("entrypoints").isJsonObject()) {
                var entrypoints = root.getAsJsonObject("entrypoints");
                for (var entry : entrypoints.entrySet()) {
                    if (!entry.getValue().isJsonArray())
                        continue;
                    for (var elem : entry.getValue().getAsJsonArray()) {
                        String raw = extractEntrypointString(elem);
                        if (raw == null || raw.isBlank())
                            continue;
                        count += protectFabricEntrypoint(context, raw);
                    }
                }
            }
        } catch (Exception e) {
            Logger.warn("FrameworkGuard skipped malformed fabric.mod.json: %s", e.getMessage());
        }
        return count;
    }

    private static String extractEntrypointString(JsonElement elem) {
        if (elem.isJsonPrimitive() && elem.getAsJsonPrimitive().isString()) {
            return elem.getAsString();
        }
        if (elem.isJsonObject()) {
            var val = elem.getAsJsonObject().get("value");
            if (val != null && val.isJsonPrimitive() && val.getAsJsonPrimitive().isString()) {
                return val.getAsString();
            }
        }
        return null;
    }

    private static int protectFabricEntrypoint(Context context, String raw) {
        int sep = raw.indexOf("::");
        var classPart = (sep >= 0 ? raw.substring(0, sep) : raw).trim();
        var memberPart = sep >= 0 ? raw.substring(sep + 2).trim() : "";
        var internal = classPart.replace('.', '/');

        Exclusions.TRIM.addClass(internal);
        if (context.hasJarClass(internal)) {
            var clazz = context.forName(internal);
            for (var method : clazz.methods()) {
                boolean matchesExplicit = !memberPart.isEmpty() && method.originalName().equals(memberPart);
                boolean matchesStandard = FABRIC_ENTRYPOINT_METHODS.contains(method.simpleOriginalName());
                if (matchesExplicit || matchesStandard) {
                    protectMethodSignature(internal + "." + method.simpleOriginalName());
                }
            }
            if (!memberPart.isEmpty()) {
                for (var field : clazz.fields()) {
                    if (field.originalName().equals(memberPart)) {
                        var pattern = internal + "." + field.simpleOriginalName();
                        Exclusions.TRIM.addField(pattern);
                        Exclusions.RENAME_FIELD.addField(pattern);
                    }
                }
            }
        }
        return 1;
    }

    private static int protectMixinConfig(byte[] bytes) {
        int count = 0;
        try {
            var root = new Gson().fromJson(new String(bytes, StandardCharsets.UTF_8), JsonObject.class);
            if (root == null)
                return 0;

            var pkg = root.has("package") && root.get("package").isJsonPrimitive()
                    ? root.get("package").getAsString().trim().replace('.', '/')
                    : "";

            if (root.has("plugin") && root.get("plugin").isJsonPrimitive() && root.get("plugin").getAsJsonPrimitive().isString()) {
                var pluginCls = root.get("plugin").getAsString().trim().replace('.', '/');
                if (!pluginCls.isEmpty()) {
                    protectMixinClass(pluginCls);
                    count++;
                }
            }

            for (var listKey : new String[]{"mixins", "client", "server"}) {
                if (!root.has(listKey) || !root.get(listKey).isJsonArray())
                    continue;
                for (var elem : root.getAsJsonArray(listKey)) {
                    if (!elem.isJsonPrimitive() || !elem.getAsJsonPrimitive().isString())
                        continue;
                    var rel = elem.getAsString().trim().replace('.', '/');
                    if (rel.isEmpty())
                        continue;
                    var full = pkg.isEmpty() ? rel : pkg + "/" + rel;
                    protectMixinClass(full);
                    count++;
                }
            }
        } catch (Exception e) {
            Logger.warn("FrameworkGuard skipped malformed mixin config: %s", e.getMessage());
        }
        return count;
    }

    private static int protectBukkitPluginYml(byte[] bytes) {
        int count = 0;
        var text = new String(bytes, StandardCharsets.UTF_8);
        for (var rawLine : text.split("\\R")) {
            var line = rawLine.trim();
            if (line.startsWith("#") || line.isEmpty())
                continue;
            for (var key : new String[]{"main:", "bootstrapper:", "loader:"}) {
                if (line.startsWith(key)) {
                    var val = line.substring(key.length()).trim().replace("\"", "").replace("'", "");
                    if (!val.isEmpty()) {
                        var internal = val.replace('.', '/');
                        Exclusions.TRIM.addClass(internal);
                        Exclusions.RENAME_CLASS.addClass(internal);
                        count++;
                    }
                }
            }
        }
        return count;
    }

    private static int protectMultiReleaseClass(String entryName, byte[] bytes) {
        int count = 0;
        int afterVer = entryName.indexOf('/', "META-INF/versions/".length());
        if (afterVer > 0 && entryName.endsWith(".class")) {
            var internal = entryName.substring(afterVer + 1, entryName.length() - 6);
            if (!internal.isEmpty()) {
                Exclusions.TRIM.addClass(internal);
                count++;
            }
        }
        if (bytes != null && bytes.length >= 10
                && (bytes[0] & 0xFF) == 0xCA && (bytes[1] & 0xFF) == 0xFE
                && (bytes[2] & 0xFF) == 0xBA && (bytes[3] & 0xFF) == 0xBE) {
            try {
                var cn = dev.kxwie.studios.kiwiguard.utils.ClassUtils.readClass(bytes);
                if (cn.superName != null) Exclusions.TRIM.addClass(cn.superName);
                if (cn.interfaces != null) cn.interfaces.forEach(Exclusions.TRIM::addClass);
                if (cn.methods != null) {
                    for (var m : cn.methods) {
                        if (m.instructions == null) continue;
                        for (var insn : m.instructions) {
                            if (insn instanceof org.objectweb.asm.tree.MethodInsnNode mi) {
                                Exclusions.TRIM.addClass(mi.owner);
                                Exclusions.TRIM.addMethod(mi.owner + "." + mi.name + mi.desc);
                            } else if (insn instanceof org.objectweb.asm.tree.FieldInsnNode fi) {
                                Exclusions.TRIM.addClass(fi.owner);
                                Exclusions.TRIM.addField(fi.owner + "." + fi.name + fi.desc);
                            } else if (insn instanceof org.objectweb.asm.tree.TypeInsnNode ti) {
                                Exclusions.TRIM.addClass(ti.desc);
                            }
                        }
                    }
                }
            } catch (Exception ignored) {
            }
        }
        return count;
    }

    private static void protectMixinClass(String internalName) {
        protectMixinPattern(internalName);
        protectMixinPattern(internalName + "$*");
    }

    private static void protectMixinPattern(String pattern) {
        Exclusions.TRIM.addClass(pattern);
        Exclusions.RENAME_CLASS.addClass(pattern);
        Exclusions.RENAME_FIELD.addClass(pattern);
        Exclusions.RENAME_METHOD.addClass(pattern);
        Exclusions.LOCAL_NAMES.addClass(pattern);
        Exclusions.LINE_NUMBERS.addClass(pattern);
        Exclusions.METHOD_SALTING.addClass(pattern);
        Exclusions.CLASS_SALTING.addClass(pattern);
        Exclusions.PARAMETER_OBFUSCATE.addClass(pattern);
        Exclusions.METHOD_MERGE.addClass(pattern);
        Exclusions.FIX_CONSTANTS.addClass(pattern);
        Exclusions.STATIC_ARRAY_SHIELD.addClass(pattern);
        Exclusions.INTEGER_ENCRYPTION.addClass(pattern);
        Exclusions.NUMBER_OBFUSCATE.addClass(pattern);
        Exclusions.ARITHMETIC_OBFUSCATE.addClass(pattern);
        Exclusions.STRING_ENCRYPTION.addClass(pattern);
        Exclusions.VIRTUALIZE.addClass(pattern);
        Exclusions.SWITCH_OBFUSCATE.addClass(pattern);
        Exclusions.REFERENCE_OBFUSCATE.addClass(pattern);
        Exclusions.FLOW_FLATTEN.addClass(pattern);
        Exclusions.FLOW_SHUFFLE.addClass(pattern);
        Exclusions.BOGUS_JUMP.addClass(pattern);
        Exclusions.EXCEPTION_FLOW.addClass(pattern);
        Exclusions.CLEAN_DEAD_CODE.addClass(pattern);
        Exclusions.STRIP_METADATA.addClass(pattern);
    }

    private static void protectMethodSignature(String fullMethodPattern) {
        Exclusions.TRIM.addMethod(fullMethodPattern);
        Exclusions.RENAME_METHOD.addMethod(fullMethodPattern);
        Exclusions.METHOD_SALTING.addMethod(fullMethodPattern);
        Exclusions.PARAMETER_OBFUSCATE.addMethod(fullMethodPattern);
        Exclusions.METHOD_MERGE.addMethod(fullMethodPattern);
        Exclusions.STRIP_METADATA.addMethod(fullMethodPattern);
    }

    private static boolean hasAnyAnnotation(JField field, Set<String> annotations) {
        for (var ann : annotations) {
            if (MemberUtils.hasAnnotation(field.core().visibleAnnotations, ann)
                    || MemberUtils.hasAnnotation(field.core().invisibleAnnotations, ann)) {
                return true;
            }
        }
        return false;
    }

    private static boolean hasAnyAnnotation(JMethod method, Set<String> annotations) {
        for (var ann : annotations) {
            if (MemberUtils.hasAnnotation(method.core().visibleAnnotations, ann)
                    || MemberUtils.hasAnnotation(method.core().invisibleAnnotations, ann)) {
                return true;
            }
        }
        return false;
    }
}
