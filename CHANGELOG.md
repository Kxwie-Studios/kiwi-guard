# Changelog

## v2.6.0

### Added
- **Line-Number Range ProGuard Export & Disambiguated Retracing**: `JMethod` captures original line-number ranges before stripping, `ProguardMappingExport` writes `start:end:` line ranges into `proguard.map`, and `ProguardRetracer` matches stack-frame line numbers to disambiguate `aggressiveOverload` method collisions instead of emitting `foo|bar|baz`.
- **Thread-Isolated `Mappings` and `Exclusions` State**: backed `Mappings` and `Exclusions` enum storage with `ThreadLocal` buckets so concurrent or repeated `Context` runs never bleed rules or renamed symbols across threads.
- **Reproducible Benchmark Harness & Release Workflow**: added `scripts/benchmark.py` (measuring JAR size and ns/op throughput across `baseline`, `mod`, `standard`, and `strong` presets) and `.github/workflows/release.yml`.

### Fixed
- **Dynamic Version Sourcing (`KiwiGuardInfo`)**: reads the version from JAR `Implementation-Version` and Maven-filtered `kiwiguard-version.properties`, eliminating stale version mismatches in `UpdateChecker`.
- **Kiwi Native `v1.4.0+` Interop (`FrameworkGuard`)**: protects relocated `dev/kxwie/studios/kiwinative/rt_*` loader packages alongside `dev/kxwie/studios/kiwinative/loader/`.
- Synced `workspace/config.json` with `README.md` (`autoProtectFrameworks`, `renameEnumConstants`, `autoTargetInternal`) and removed 11 unused legacy scratch test files under `src/test/java/dev/test/`.

## v2.5.0

### Added
- Preserved Java serialization hooks (`writeObject`, `readObject`, `serialPersistentFields`) during `TrimTransformer`, avoided unnamed root packages in JPMS module JARs, remapped Multi-Release `META-INF/versions/*` overrides to match renamed root classes, and updated `ProguardRetracer` for JDK 9+ module/classloader stack frames and `Native Method` frames.

## v2.4.0

### Added
- **`QuiltModJsonHandler` (`quilt.mod.json`)**: remaps `quilt_loader.entrypoints` class references when classes are renamed, matching `FabricModJsonHandler`.
- **Stacktrace Retracer CLI (`--retrace=<proguard.map> [--trace=<file>]`) & `--mapOut=<path>`**: restores original class, method, and source filenames from obfuscated crash stack traces directly from the CLI and supports custom mapping output paths.
- **Native / JNI & Kiwi Native Auto-Protection**: `FrameworkGuard` automatically preserves classes declaring `native` methods (and `KiwiNativeLoader` classes) so JNI signatures and `Kiwi Guard -> Kiwi Native` pipelines remain intact; also excludes `@Mixin` classes from `cleanDeadCode`.
- **State-Machine CFG Flattening & Stream-Cipher `invokedynamic` References**: `ControlFlowFlatteningTransformer` rewrites intra-group `GOTO` exits directly into state-variable transitions targeting the dispatcher, and `ReferenceObfuscationTransformer` replaces single 16-bit XOR with a 32-bit position-dependent stream cipher.
- **Indexed $O(1)$ `Mappings` & Lazy `jrt:/` JDK Class Resolution**: replaces linear `Mappings` scans in dictionaries with indexed key/prefix sets and loads JDK runtime classes lazily on demand instead of walking all 25,000+ `jrt:/` `.class` files up front.

### Fixed
- Resized `visibleParameterAnnotations` / `invisibleParameterAnnotations` (and annotable parameter counts) inside `JMethod.allocParameter` to prevent `AnnotationFormatError` on parameter-annotated salted methods.
- Replaced 1-hop `impactedClasses` in `MethodSaltTransformer` with transitive BFS across parents/children (fixes diamond interfaces) and reused cached caller frames.
- Routed `DefaultIntegerDecryptor` and `DefaultIntegerInitializer` RNG through `Context.random(...)` so `--seed` builds are deterministic with `integerEncrypt` enabled.
- Widened package-private excluded peer classes/members safely when sibling classes in the same package are moved out by `ClassRenameTransformer`.
- Coupled `CondyStringDecryptor` to `clazz.salt()` and eliminated the unused `[Ljava/lang/Object;` cache field on `ConstantDynamic` classes; removed `.intern()` from `XorStringInitializer`; scheduled `BogusJumpTransformer` before `ArithmeticObfuscationTransformer`; removed `IGNORE_INTEGER` on `MethodParameterObfuscationTransformer`'s expected token check.

## v2.3.0

### Added
- **`ConstantDynamic` string loading (`CondyStringDecryptor`)**: Java 11+ classes can now load encrypted strings via `CONSTANT_Dynamic` (`mode: "condy"` or enabled by default in `"mixed"` via `useCondy: true`), binding decryption to `MethodHandles.Lookup.lookupClass()` and per-callsite names with native JVM caching.
- **Switch bijection pass (`SwitchObfuscationTransformer` / `obfuscateSwitches`)**: rewrites `TABLESWITCH` and `LOOKUPSWITCH` dispatchers into salt-coupled bijective `(v * oddMul) ^ mask` `LOOKUPSWITCH` tables with decoy trampolines.
- **Nested & affine MBA rewriting**: `ArithmeticObfuscationTransformer` adds 32-bit modular-inverse affine wrappers, 2-level nested identities, opaque-zero mixing, 3-variant `LXOR`/`LOR`/`LAND`, and `IINC` MBA expansion.
- **Diverging live-local opaque predicates**: `BogusJumpTransformer` seeds predicates from live `int` locals when unsalted and terminates unreachable dead branches with `IllegalStateException` traps instead of immediately merging back into the real block.
- **Active parameter binding**: `MethodParameterObfuscationTransformer` binds appended `int` parameters to salt-derived per-method tokens verified on entry instead of passing dead `ICONST_0`.
- **Auto-internal `referenceObfuscate` in `--preset=strong`**: added `autoTargetInternal` setting (enabled automatically in `--preset=strong`) and enabled `classSalting` + `obfuscateSwitches` in direct CLI presets.

### Fixed
- **Modern Java 17/21 correctness**: passed Multi-Release `META-INF/versions/*` entries through untouched, protected `module-info.class` from trimming/renaming/version inflation, enforced bidirectional `NestHost`/`NestMembers` and `sealed`/`PermittedSubclasses` package affinity, and kept `core.parameters` in sync with injected parameters.
- **Serialization, records, and sibling rename collisions**: preserved `writeObject`/`readObject`/`writeReplace`/`readResolve` and record accessors during salting and parameter obfuscation, checked all sibling classes in `impactedClasses` when allocating renamed method/field names, and guarded the JVM 255-slot parameter ceiling and `LdcInsnNode(Handle)` dynamic calls.
- **String decryption caching & AES key scrambling**: cached decrypted `String`s directly in `cacheName` instead of retaining `StackTraceElement[]` arrays on heap, and scrambled AES key/IV material in `<clinit>` using split salt-masked arrays.
- **`FrameworkGuard`, `ReferenceObfuscation`, and CLI**: covered all 21 passes plus `$*` inner classes on `@Mixin`, added `quilt.mod.json`, `mods.toml`/`neoforge.mods.toml`, `MANIFEST.MF` `MixinConfigs`, Java agent `premain`/`agentmain`, and SPI `provider()` protection; fixed inherited `protected` checks and final-field writes in `ReferenceObfuscationTransformer`; fixed `--init` `exclusions.json` schema (`{"global": {"class": []}}`) and non-zero exit when class export fails; routed remaining RNGs through `Context.random(...)` for full `--seed` reproducibility.

## v2.2.0

### Added
- **JDK 17+ runtime compatibility**: Lowered compilation target from `--release 21` to `--release 17` so `kiwi-guard-2.2.0.jar` runs directly on JDK 17, 21, and 25 while ASM 9.9.1 continues protecting JDK 25 bytecode.
- **Direct CLI preset mode**: `--in=<in.jar> --out=<out.jar> [--preset=standard|strong|mod] [--libs=<dir>]` for one-command obfuscation without manually writing JSON configs.
- **Workspace scaffolding & CLI flags**: Added `--init` (generates starter `workspace/config.json` and `workspace/exclusions.json`), `-V`/`--version`, and `-h`/`--help`.
- **Polymorphic MBA & expanded opaque predicates**: `ArithmeticObfuscationTransformer` now rotates across multiple bit-exact MBA identities per operator and adds `LAND`/`LOR` rewriting; `BogusJumpTransformer` adds two additional number-theoretic opaque predicate families (6 total).

## v2.1.0

### Added
- Renamed project and artifact from `KxwieGuard` to **Kiwi Guard** (`dev.kxwie.studios:kiwi-guard`).
- `ArithmeticObfuscationTransformer` (`obfuscateArithmetic`): bit-exact Mixed Boolean-Arithmetic (MBA) pass rewriting `IADD`, `ISUB`, `IXOR`, `IAND`, `IOR`, `LADD`, `LSUB`, and `LXOR`.
- `FrameworkGuard` (`autoProtectFrameworks`, enabled by default): automatically protects SpongePowered `@Mixin` / `*.mixins.json`, Fabric `fabric.mod.json` entrypoints, Forge/NeoForge `@Mod` & `@SubscribeEvent`, `META-INF/services/*` SPI providers, and `META-INF/MANIFEST.MF` entry classes.
- `ServiceProviderHandler` in `ResourceHandler` to remap `META-INF/services/*` service provider filenames and implementation class names.
- `renameEnumConstants` option (default `false`) in `FieldRenameTransformer` to keep `ACC_ENUM` constant names intact for reflection, codecs, and Java 21 enum switches.
- End-to-end JUnit 5 battle tests obfuscating and executing a full runnable Snake game JAR (`BufferedImage` rendering, Swing `KeyAdapter`, lambdas, enums, records, `synchronized` game loop) and a Fabric/Mixin/Forge/SPI Minecraft mod fixture.

### Fixed
- Skipped private `INVOKEVIRTUAL` nestmate calls, cross-class private/protected fields, and `@CallerSensitive` JDK APIs in `ReferenceObfuscationTransformer` to eliminate runtime `IllegalAccessException` crashes.
- Preserved `NestHost` package affinity in `ClassRenameTransformer` when an outer class is excluded from renaming.
- Routed all remaining transformer randomness through `Context.random(...)` so `--seed` builds are deterministic across the entire 21-pass pipeline.
- Added safe method instruction ceilings (`MAX_METHOD_INSNS`) across flow, bogus-jump, exception-flow, and arithmetic MBA passes to prevent JVM 65KB `MethodTooLargeException` on large mod methods.
- Guarded non-`MethodInsnNode` edges in `MethodSaltTransformer`.

## v2.0.0

- Added `NumberObfuscationTransformer`, `MetadataStripTransformer`, AES-256-CBC string encryption, salt-seeded opaque predicates, cross-package access widening, `--verify` ASM checking, `--seed` deterministic runs, ProGuard mapping export, Maven Wrapper, and JUnit 5 test suite on JDK 21+.

## v1.0.0

- Initial release with renaming, salting, constant/string/integer encryption, control-flow flattening/shuffling, bogus jumps, exception flow, dead code cleanup, and `invokedynamic` reference obfuscation.
