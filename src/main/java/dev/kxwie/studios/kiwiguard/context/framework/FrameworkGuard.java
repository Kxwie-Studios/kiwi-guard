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
            "onPreLaunch()V"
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
            protectedClasses += protectManifestEntries(manifestBytes);
        }

        for (var entry : resources.entrySet()) {
            var name = entry.getKey();
            if (name.startsWith("META-INF/services/") && !name.endsWith("/")) {
                protectedClasses += protectServiceProviders(name, entry.getValue());
            } else if (name.endsWith("mixins.json")) {
                mixinConfigs.add(name);
            }
        }

        var fabricBytes = resources.get("fabric.mod.json");
        if (fabricBytes != null) {
            protectedClasses += protectFabricMod(context, fabricBytes, mixinConfigs);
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

            for (var ann : MOD_CLASS_ANNOTATIONS) {
                if (clazz.isAnnotatedBy(ann)) {
                    Exclusions.TRIM.addClass(clazz.originalName());
                    protectedClasses++;
                    break;
                }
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

    private static int protectManifestEntries(byte[] bytes) {
        int count = 0;
        try {
            var manifest = new Manifest(new ByteArrayInputStream(bytes));
            var attrs = manifest.getMainAttributes();
            for (var attr : MANIFEST_CLASS_ATTRS) {
                var val = attrs.getValue(attr);
                if (val != null && !val.isBlank()) {
                    var internal = val.trim().replace('.', '/');
                    Exclusions.TRIM.addClass(internal);
                    count++;
                }
            }
        } catch (Exception ignored) {
        }
        return count;
    }

    private static int protectServiceProviders(String resourceName, byte[] bytes) {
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
            count++;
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

    private static void protectMixinClass(String internalName) {
        Exclusions.TRIM.addClass(internalName);
        Exclusions.RENAME_CLASS.addClass(internalName);
        Exclusions.RENAME_FIELD.addClass(internalName);
        Exclusions.RENAME_METHOD.addClass(internalName);
        Exclusions.METHOD_SALTING.addClass(internalName);
        Exclusions.CLASS_SALTING.addClass(internalName);
        Exclusions.PARAMETER_OBFUSCATE.addClass(internalName);
        Exclusions.INTEGER_ENCRYPTION.addClass(internalName);
        Exclusions.STRING_ENCRYPTION.addClass(internalName);
        Exclusions.REFERENCE_OBFUSCATE.addClass(internalName);
        Exclusions.FLOW_FLATTEN.addClass(internalName);
        Exclusions.FLOW_SHUFFLE.addClass(internalName);
        Exclusions.STRIP_METADATA.addClass(internalName);
    }

    private static void protectMethodSignature(String fullMethodPattern) {
        Exclusions.TRIM.addMethod(fullMethodPattern);
        Exclusions.RENAME_METHOD.addMethod(fullMethodPattern);
        Exclusions.METHOD_SALTING.addMethod(fullMethodPattern);
        Exclusions.PARAMETER_OBFUSCATE.addMethod(fullMethodPattern);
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
