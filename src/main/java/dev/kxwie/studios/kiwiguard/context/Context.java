package dev.kxwie.studios.kiwiguard.context;

import dev.kxwie.studios.kiwiguard.analysis.ref.ReferenceGraph;
import dev.kxwie.studios.kiwiguard.classgen.impl.SaltDispatcherClassGenerator;
import dev.kxwie.studios.kiwiguard.context.asm.HierarchyClassWriter;
import dev.kxwie.studios.kiwiguard.context.exception.MissingMemberException;
import dev.kxwie.studios.kiwiguard.context.exception.MissingWorkspaceItemException;
import dev.kxwie.studios.kiwiguard.context.framework.FrameworkGuard;
import dev.kxwie.studios.kiwiguard.context.hierarchy.IHierarchy;
import dev.kxwie.studios.kiwiguard.context.hierarchy.SimpleHierarchy;
import dev.kxwie.studios.kiwiguard.context.library.LibraryLoader;
import dev.kxwie.studios.kiwiguard.context.order.ClassInitOrderHandler;
import dev.kxwie.studios.kiwiguard.context.resource.ResourceHandler;
import dev.kxwie.studios.kiwiguard.exclude.Exclusions;
import dev.kxwie.studios.kiwiguard.log.Logger;
import dev.kxwie.studios.kiwiguard.naming.Mappings;
import dev.kxwie.studios.kiwiguard.naming.dictionary.AggressiveDictionary;
import dev.kxwie.studios.kiwiguard.naming.dictionary.IDictionary;
import dev.kxwie.studios.kiwiguard.naming.dictionary.SimpleDictionary;
import dev.kxwie.studios.kiwiguard.property.GlobalPropertyContainer;
import dev.kxwie.studios.kiwiguard.reference.ReferenceManager;
import dev.kxwie.studios.kiwiguard.transform.Transformer;
import dev.kxwie.studios.kiwiguard.tree.impl.JClass;
import dev.kxwie.studios.kiwiguard.utils.ClassUtils;
import dev.kxwie.studios.kiwiguard.utils.Utils;
import org.objectweb.asm.ClassWriter;
import org.objectweb.asm.tree.ClassNode;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.nio.file.Files;
import java.security.SecureRandom;
import java.util.*;
import java.util.jar.JarOutputStream;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;


public class Context {
    private String input, output, libPath, javaPath;
    private final Map<String, JClass> classes, artificials, libraries, excluded;
    private int writerFlags;
    private int version;
    private int failedClasses;
    private boolean computeFrames, aggressiveOverload, verifyOutput, autoProtectFrameworks = true;
    private Long seed;
    private String dictionaryString;
    private String watermark;

    private final ResourceHandler resourceHandler;
    private final LibraryLoader libraryLoader;
    private final IHierarchy hierarchy;
    private final ReferenceGraph referenceGraph;
    private final GlobalPropertyContainer propertyContainer;
    private final ClassInitOrderHandler initOrder;
    private final ReferenceManager referenceManager;
    private final SaltDispatcherClassGenerator saltDispatcherGen;
    private IDictionary dictionary;

    private final List<Transformer> transformers;

    private Context() {
        this.dictionaryString = "abcdefghijklmnopqrstuvwxyzABCDEFGHIJKLMNOPQRSTUVWXYZ";
        this.watermark = ""; 
        this.classes = new java.util.LinkedHashMap<>();
        this.artificials = new java.util.LinkedHashMap<>();
        this.libraries = new java.util.LinkedHashMap<>();
        this.excluded = new java.util.LinkedHashMap<>();
        this.transformers = new ArrayList<>();

        this.resourceHandler    = new ResourceHandler(this);
        this.hierarchy          = new SimpleHierarchy(this);
        this.libraryLoader      = new LibraryLoader(this, javaPath);
        this.referenceGraph     = new ReferenceGraph(this);
        this.propertyContainer  = new GlobalPropertyContainer();
        this.initOrder          = new ClassInitOrderHandler(this);
        this.referenceManager   = new ReferenceManager(this);
        this.saltDispatcherGen  = new SaltDispatcherClassGenerator();

        this.writerFlags = ClassWriter.COMPUTE_MAXS;
    }

    
    public Context initialize() {
        if (!computeFrames) {
            Logger.warn("------------------------------------------------");
            Logger.warn("You've disabled frame computation, you will not receive any support. Enable it in config with computeFrames");
            Logger.warn("------------------------------------------------");
        }

        if(aggressiveOverload) {
            this.dictionary = new AggressiveDictionary(this, dictionaryString);
        } else {
            this.dictionary     = new SimpleDictionary(this, dictionaryString);
        }

        Logger.info("Loading libraries...");
        this.libraryLoader.setJavaPath(javaPath);
        this.libraryLoader().loadLibraries(libPath);

        Logger.info("Reading input JAR...");
        this.readJar();

        if (seed != null) {
            for (var clazz : classes.values()) {
                for (var method : clazz.methods()) {
                    method.setSeed(random("method-seed:" + clazz.originalName() + "." + method.simpleOriginalName()).nextInt());
                }
            }
        }

        Logger.info("Building hierarchy...");
        this.hierarchy.build();
        FrameworkGuard.apply(this);
        return this;
    }

    private static volatile File workspaceDir = new File("workspace");

    public static void setWorkspaceDir(File dir) {
        workspaceDir = dir != null ? dir : new File("workspace");
    }

    public static File workspaceDir() {
        return workspaceDir;
    }

    public static void resetGlobalState() {
        Mappings.clearAll();
        Exclusions.clearAll();
    }

    private void readJar() {
        if (input == null || input.isBlank())
            throw new IllegalArgumentException("Input file path must not be null or blank");

        var file = new File(input);
        if(!file.exists())
            throw new IllegalArgumentException("Input file `" + input + "` does not exist");

        try (var zip = new ZipFile(file)) {
            var entries = zip.stream()
                    .sorted(java.util.Comparator.comparing(ZipEntry::getName))
                    .toList();
            for(var entry : entries) {
                if(entry.isDirectory())
                    continue;

                var name = entry.getName();
                byte[] bytes;
                try (var is = zip.getInputStream(entry)) {
                    bytes = is.readAllBytes();
                }

                if (name.startsWith("META-INF/versions/")) {
                    resourceHandler.add(name, bytes);
                    continue;
                }

                if(name.endsWith(".class")) {
                    var clazz = new JClass(ClassUtils.readClass(bytes));
                    if (!clazz.isModule()) {
                        version = Math.max(clazz.version(), version);
                    }

                    if(Exclusions.GLOBAL.excluded(clazz)) {
                        clazz.setLibrary();
                        addExcluded(clazz);
                        continue;
                    }

                    add(clazz);
                    continue;
                }

                if(name.endsWith(".jar")) {
                    libraryLoader.parseJar(bytes);
                    resourceHandler.add(name, bytes);
                    continue;
                }

                resourceHandler.add(name, bytes);
            }
        } catch (IOException e) {
            throw new IllegalStateException("Failed to read input JAR `" + input + "`: " + e.getMessage(), e);
        }
    }

    public Context transform(Transformer... transformers) {
        this.transformers.addAll(Arrays.asList(transformers));
        long startNanos = System.nanoTime();

        for(var transformer : transformers) {
            Logger.info("Running '%s'", transformer.name());
            transformer.transform(this);
            Logger.success("Completed running '%s' with %s changes", transformer.name(), transformer.changes());
            Logger.info("");
        }

        long elapsedMs = (System.nanoTime() - startNanos) / 1_000_000L;
        Logger.info("Finished %s transformer(s) in %sms", transformers.length, elapsedMs);
        return this;
    }

    public Context transform() {
        long startNanos = System.nanoTime();
        for(var transformer : transformers) {
            Logger.info("Running '%s'", transformer.name());
            transformer.transform(this);
            Logger.success("Completed running '%s' with %s changes", transformer.name(), transformer.changes());
            Logger.info("");
        }
        long elapsedMs = (System.nanoTime() - startNanos) / 1_000_000L;
        Logger.info("Finished %s transformer(s) in %sms", transformers.size(), elapsedMs);
        return this;
    }

    @SuppressWarnings("all")
    public Context exportJar() {
        Logger.info("Exporting JAR...");

        if (output == null || output.isBlank())
            throw new IllegalArgumentException("Output file path must not be null or blank");

        var outputFile = new File(output);
        if (outputFile.getParentFile() != null && !outputFile.getParentFile().exists()) {
            outputFile.getParentFile().mkdirs();
        }

        this.failedClasses = 0;
        try (var jos = new JarOutputStream(new FileOutputStream(outputFile))) {
            resourceHandler().handleManifestFirst(jos);

            var classes = new ArrayList<>(jarClasses());
            classes.addAll(artificials().values());

            for(var clazz : classes) {
                var writer = new HierarchyClassWriter(this);
                try {
                    clazz.core().accept(writer);
                } catch (Exception e) {
                    this.failedClasses++;
                    Logger.error("Error writing class %s: %s", clazz.name(), e.getMessage());
                    e.printStackTrace();
                    continue;
                }

                jos.putNextEntry(new ZipEntry(clazz.name() + ".class"));
                jos.write(writer.toByteArray());
                jos.closeEntry();
            }

            resourceHandler().handleRemaining(jos);
        } catch (IOException e) {
            Logger.error("Error writing output JAR: %s", e.getMessage());
            throw new IllegalStateException("Failed to export output JAR `" + output + "`", e);
        }

        if (this.failedClasses > 0) {
            Logger.warn("Exported JAR with %s failed class(es)!", this.failedClasses);
        } else {
            Logger.success("Exported JAR successfully!");
        }
        Logger.success("%s (%skb) -> %s (%skb)",
                input, Utils.bytesToKB(new File(input).length()),
                output, Utils.bytesToKB(outputFile.length())
        );
        return this;
    }

    
    
    

    public List<Transformer> transformers() {
        return transformers;
    }

    public IDictionary dictionary() {
        return dictionary;
    }

    public ResourceHandler resourceHandler() {
        return resourceHandler;
    }

    public IHierarchy hierarchy() {
        return hierarchy;
    }

    public LibraryLoader libraryLoader() {
        return libraryLoader;
    }

    public ReferenceGraph referenceGraph() {
        return referenceGraph;
    }

    public GlobalPropertyContainer properties() {
        return propertyContainer;
    }

    public ClassInitOrderHandler initOrder() {
        return initOrder;
    }

    public ReferenceManager referenceManager() {
        return referenceManager;
    }

    public SaltDispatcherClassGenerator saltDispatcher() {
        return saltDispatcherGen;
    }

    public int writerFlags() {
        return writerFlags;
    }

    public static String readWorkspaceString(String item) {
        try {
            return Files.readString(getFromWorkspace(item).toPath());
        } catch (IOException ignored) {
            var e = new MissingWorkspaceItemException(item);
            Logger.error(e.getMessage());
            throw e;
        }
    }

    public static File getFromWorkspace(String item) {
        return new File(workspaceDir, item);
    }

    public String in() {
        return input;
    }

    public String out() {
        return output;
    }

    public String libs() {
        return libPath;
    }

    
    
    

    public boolean hasClass(String internal) {
        return hasJarClass(internal) || hasLibClass(internal) || hasArtificial(internal);
    }

    public boolean hasLibClass(String internal) {
        if (libraries.containsKey(internal))
            return true;
        return libraryLoader.resolveRuntimeClass(internal) != null;
    }

    public boolean hasJarClass(String internal) {
        return classes.containsKey(internal) || excluded.containsKey(internal);
    }

    public boolean hasArtificial(String internal) {
        return artificials.containsKey(internal);
    }

    public boolean hasModuleDescriptor() {
        for (var c : classes.values()) {
            if (c.isModule()) return true;
        }
        for (var c : excluded.values()) {
            if (c.isModule()) return true;
        }
        return false;
    }

    public JClass createClass(String superName, int access) {
        var _node = new ClassNode();
        String pkg = hasModuleDescriptor() ? "kg/internal/" : "";
        _node.name = dictionary.newClassName(pkg);
        _node.superName = superName;
        _node.access = access;
        _node.version = version;

        return new JClass(_node);
    }

    public JClass forName(String name) {
        var clazz = classes.get(name);
        if(clazz == null) clazz = libraries.get(name);
        if(clazz == null) clazz = excluded.get(name);
        if(clazz == null) clazz = artificials.get(name);
        if(clazz == null) clazz = libraryLoader.resolveRuntimeClass(name);

        if(clazz == null)
            throw new MissingMemberException(name);

        return clazz;
    }

    public void add(JClass clazz) {
        classes.put(clazz.name(), clazz);
    }

    public void addExcluded(JClass clazz) {
        excluded.put(clazz.name(), clazz);
    }

    public void addArtificial(JClass clazz) {
        artificials.put(clazz.name(), clazz);
        if (clazz.superName() != null && hasClass(clazz.superName())) {
            hierarchy.build(clazz);
        }
    }

    public void addLibrary(JClass clazz) {
        libraries.put(clazz.name(), clazz);
    }

    public List<JClass> jarClasses() {
        var list = new ArrayList<>(classes.values().stream().toList());
        list.addAll(excluded.values());
        return list;
    }

    public List<JClass> classes() {
        return classes.values().stream().toList();
    }

    public List<JClass> transformTargets() {
        var list = new ArrayList<JClass>(classes.size() + artificials.size());
        list.addAll(classes.values());
        list.addAll(artificials.values());
        return list;
    }

    public <T extends Transformer> T findTransformer(Class<T> type) {
        for (var t : transformers) {
            if (type.isInstance(t)) {
                return type.cast(t);
            }
        }
        return null;
    }

    public Map<String, JClass> classMap() {
        return classes;
    }

    public Map<String, JClass> libraries() {
        return libraries;
    }

    public Map<String, JClass> artificials() {
        return artificials;
    }

    public Map<String, JClass> excluded() {
        return excluded;
    }

    public boolean doesComputeFrames() {
        return computeFrames;
    }

    public int version() {
        return version == 0 ? org.objectweb.asm.Opcodes.V17 : version;
    }

    public int failedClasses() {
        return failedClasses;
    }

    public String dictionaryString() {
        return dictionaryString;
    }

    public String watermark() {
        return watermark;
    }

    public boolean aggressiveOverload() {
        return aggressiveOverload;
    }

    public boolean verifyOutput() {
        return verifyOutput;
    }

    public boolean autoProtectFrameworks() {
        return autoProtectFrameworks;
    }

    public boolean hasSeed() {
        return seed != null;
    }

    public Long seed() {
        return seed;
    }

    public Random random(String saltKey) {
        if (seed == null) {
            return new SecureRandom();
        }
        long mixed = seed ^ ((long) saltKey.hashCode() * 0x9E3779B97F4A7C15L);
        return new Random(mixed);
    }

    public static Context newInstance() {
        return new Context();
    }

    public Context in(String input) {
        this.input = input;
        return this;
    }

    public Context out(String output) {
        this.output = output;
        return this;
    }

    public Context libs(String libPath) {
        this.libPath = libPath;
        return this;
    }

    public Context setAggressiveOverload(boolean aggressiveOverload) {
        this.aggressiveOverload = aggressiveOverload;
        return this;
    }

    public Context setVerifyOutput(boolean verifyOutput) {
        this.verifyOutput = verifyOutput;
        return this;
    }

    public Context setAutoProtectFrameworks(boolean autoProtectFrameworks) {
        this.autoProtectFrameworks = autoProtectFrameworks;
        return this;
    }

    public Context setSeed(Long seed) {
        this.seed = seed;
        return this;
    }

    public Context javaPath(String javaPath) {
        this.javaPath = javaPath;
        return this;
    }

    public Context computeFrames() {
        this.computeFrames = true;
        this.writerFlags |= ClassWriter.COMPUTE_FRAMES;
        return this;
    }

    public Context setDictionary(String str) {
        this.dictionaryString = str;
        return this;
    }

    public Context setWatermark(String str) {
        this.watermark = str;
        return this;
    }
}
