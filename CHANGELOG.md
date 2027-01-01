# Changelog

## v3.4.0

### Added
- **Hashed anti-agent guard pass (`AntiAgentTransformer`, `antiAgent`, enabled in `strong` and `max`)**: Injects a build-salted polynomial hash check over `RuntimeMXBean.getInputArguments()` into `<clinit>` and `main(String[])` to detect `-javaagent`, `-agentlib:`, `-agentpath`, `-xrunjdwp:`, and `-xdebug` without leaving plaintext flag strings in the JAR, throwing `VerifyError` before protected business classes execute.

### Changed
- **Faster C2-budgeted Mini-VM execution (`VmRuntimeGenerator`, `BytecodeVirtualizerTransformer`)**: Added a 4-deep `ThreadLocal` scratch pool to eliminate per-call `long[]`/`Object[]` frame allocations, pre-spread and cached `MethodHandle` targets using `invokeExact(Object[])`, and hardened `wbEncBlinded32` with table-barrier encoding, cutting `max` p99 latency to `~19.5 us` (`2.56 us` mean) with `0` JVM Z3 or SiMBA/Quad collapses.
- **Removed unprotected VM string fallback (`StringEncryptTransformer`)**: Dropped the separate `vmFallbackDecryptor` path so virtualized methods never emit an auxiliary unguarded string decryptor alongside the VM runtime.

### Fixed
- **Native frame skipping in `StackFrameProbeClassGenerator`**: Skipped `StackFrame.isNativeMethod()` frames when walking callers so `Kiwi Guard -> Kiwi Native -> kiwi-llvm` 3-layer chains resolve the true Java caller frame instead of a JNI bridge frame.

## v3.3.0

### Changed
- **2-share S-box SPN opaque predicates (`OpaqueSBoxClassGenerator`, `BogusJumpTransformer`)**: Replaced algebraic Rivest polynomial opaque checks with a build-generated 2-share 256-byte static S-box SPN bijection helper class (`OpaqueSBoxClassGenerator`) coupled to live local variables, dropping interprocedural JVM Z3 opaque cracks (even when static helpers and `int[]` S-box tables are inlined into SMT) to `0/76` (`standard`), `0/97` (`strong`), and `0/75` (`max`).
- **XorShift-wrapped quadratic MBA and array-bounced `IMUL`/constant paths (`ArithmeticObfuscationTransformer`, `IntegerEncryptTransformer`, `NumberObfuscationTransformer`, `ControlFlowFlatteningTransformer`, `MathPermutations`)**: Wrapped 32-bit and 64-bit quadratic permutation polynomials with invertible `x ^= x >>> sh` XorShift layers across `emitQuadWrap32`, `emitQuadWrap64`, `buildIfIcmpEqNe`, and `synthesizeNonlinearInt`, bounced `IMUL` operands and 3-variable `IADD`/`ISUB`/long MBA intermediates through the per-method `int[4] mbaMem` scratchpad seeded with `System.identityHashCode(mbaMem)` in 0-arg methods, mixed runtime entropy into `paccVar` in 0-arg flattened methods, and removed the fallback golden-ratio constant in `MathPermutations`. Verified `0/2,105` JVM SiMBA and degree-2 polynomial collapses across `standard`, `strong`, and `max` with zero leaks and 4-thread concurrency intact.

## v3.2.0

### Changed
- **HotSpot C2 JIT compilation budget for VM and obfuscation passes (`VmRuntimeGenerator`, `ASMUtils`, transformers)**: Extracted `wbEncBlinded32` and `wbEncLongStep` helpers to bring generated VM `exec()` from 8,185 bytes down to 7,221 bytes (under HotSpot C2's 8,000-byte `HugeMethodLimit`), added C2-safe bytecode size budgets (`4,400-5,600` bytes) across arithmetic, CFF, bogus-jump, integer, shuffle, and exception passes, and excluded generated VM and stack-probe helpers from redundant nested flow/MBA inflation.
- **Fast caller-bound authentication (`StaticArrayShieldTransformer`, `VmRuntimeGenerator`, `StackFrameProbeClassGenerator`)**: Replaced per-read `StackWalker.walk()` overhead on shielded static arrays with a per-JVM nonce minted once in `<clinit>` via `StackWalker` (`mintCaller()`), cached a single `static final StackWalker` instance inside the generated probe class (with per-build randomized hash constants replacing textbook FNV defaults), and added a fast private-`Lookup` owner check in `VmRuntimeGenerator`. Measured steady-state latency dropped from `24.9 us -> 138 ns` (`standard`, 180x faster), `26.9 us -> 236 ns` (`strong`, 114x faster), and `8.61 ms -> 4.19 us` (`max`, 2,053x faster, with cold start down from `14.6 s -> 226 ms`).

## v3.1.0

### Added
- **Zero-unmasking encoded-domain whitebox VM ALU (`VmIsa`, `VmRuntimeGenerator`)**: Packed 6 build-unique encrypted static `int[]` tables into the generated VM runtime (2-share masked 256-byte S-box `sboxS0`/`sboxS1` plus nibble whitebox tables `wbXor`, `wbAnd`, `wbOr`, `wbAdd`) unpacked in `<clinit>`. Added `sboxArx64`, `nextRegKey`, and encoded-domain nibble ALU helpers (`wbEncBin32`, `wbEncAddSub32`, `wbEncXor64`, `wbEncAddSub64`) operating directly on `(ea, ka, eb, kb, knew)` with zero plaintext operand or result materialization. Seeded a per-frame `long[1] saccBoxVar` from live caller token, method ID, and method arguments across 4 S-box-ARX rounds, routing all aliases of `IADD`, `ISUB`, `IXOR`, `IAND`, `IOR`, `IINC`, `LADD`, `LSUB`, `LXOR`, `FUSED_IADD_IXOR`, and `FUSED_IXOR_IADD` through distinct blinded-mask whitebox paths.
- **Input-entangled `paccVar` in CFG flattening (`ControlFlowFlatteningTransformer`)**: Seeds a 32-bit `paccVar` from primitive integer/long method arguments via 2 ARX rounds, masking `stVar ^ paccVar` and stepping `paccVar` on every transition so static CFG reconstruction cannot invert state IDs without input context.
- **Per-method `int[4]` array scratchpad bounce in JVM MBA (`ArithmeticObfuscationTransformer`)**: Allocates a method-head `int[4] mbaMem` array for non-constructor methods and routes synthesized integer MBA intermediates through XOR-masked `mbaMem[(z ^ slotSalt) & 3]` `IASTORE`/`IALOAD` bounces, breaking pure-stack SSA linear MBA simplifiers while staying clean under ASM `CheckClassAdapter`.

### Fixed
- **CFF local normalization with pre-salt initialized locals (`ControlFlowFlatteningTransformer`)**: Tracks locals stored prior to `saltStoreInsn` (`storedBeforeSalt`) and excludes them from zero/null normalization so `mbaMem` stays initialized across flattened dispatchers and try-catch blocks.

## v3.0.0

### Added
- **Register-Based Bytecode Virtualizer (`virtualize`, `@KiwiVirtualize`)**: compiles eligible methods into per-build randomized 16-bit opcodes routed through a 2-tier bucket dispatcher (`tableswitch` over 4 inner `lookupswitch` tables with 8 decoy trap opcodes), distinct MBA/blinded handler blocks per ALU alias, 3 fused superinstructions (`IADD+IXOR`, `IMUL+IADD`, `IXOR+IADD`), encoded-domain rolling-key `long[]` registers (`pVar ^ mVar`), live `StackWalker` caller-identity binding on the method token, and dynamic `MethodHandle` dispatch. The generated VM runtime itself is obfuscated by the MBA and control-flow flattening passes.
- **2-Share Static Array Shield (`staticArrayShield`)**: detects read-only non-escaping `static final int[]` and `byte[]` tables in `<clinit>`, deletes the plaintext array fields from the class, and replaces element reads (`IALOAD`/`BALOAD`, including enhanced for-loop cached locals) with two independently permuted backing arrays masked by a per-build randomized `ArxMix64` mixer and live `StackWalker` caller binding on non-virtualized call sites.
- **Polymorphic Ephemeral `StackWalker`-Bound Strings (`InlineEphemeralStringDecryptor`)**: decrypts per-callsite outside-in interleaved string blobs across 3 polymorphic cipher families (XOR stream, rolling add/sub with ciphertext feedback, and 16-bit rotate-XOR with ciphertext feedback) keyed by per-build randomized `StackFrameProbeClassGenerator` hashes and `ArxMix64`, zeroes both input and output `char[]` buffers before returning, and disables `.intern()` and global `Object[]` caches by default (`ephemeralStrings = true`).
- **Asymmetric Disguised-Twin Opaque Predicates (`BogusJumpTransformer`)**: replaces textbook MBA and symmetric `P(x) != P(x ^ d)` checks with 4 degree-3 Rivest disguised-twin polynomial invariants (`P(x)` in Horner form vs pre-expanded blinded `Q(x) = P(x + d)`).
- **Live Stackless Trap Dispatch (`exceptionFlow`)**: generates a stackless custom `RuntimeException` carrying an encrypted token and rewrites selected transitions into overlapping `try` ranges caught by a shared `catch` dispatcher.
- **Method Merging (`methodMerge`) & Local-Slot Multiplexing (`localNames.multiplexSlots`)**: merges eligible `private static` helpers (both exact-signature and erased packed signatures) behind an encrypted `LOOKUPSWITCH` selector and reuses non-overlapping single-word local slots across disjoint types.
- **`--preset=max` CLI Preset**: enables the full 25-pass stack including `virtualize`, `staticArrayShield`, `methodMerge`, `exceptionFlow`, density-1 nonlinear MBA, small-int encryption, and auto-targeted internal `invokedynamic` references.

### Changed
- **Rolling-Key Control Flow Flattening (`controlFlowFlatten`)**: normalizes local types, splits mixed-kind primitive slots, spills cross-block stack values, rewrites conditional, fallthrough, `GOTO`, and switch edges into rolling-key nonlinear state transitions, and adds 4-10 state-mutating decoy cases.
- **Nonlinear MBA (`obfuscateArithmetic`)**: adds invertible 32-bit and 64-bit quadratic permutation polynomials, 3-variable live-local MBA identities, and coverage for `IMUL`, `ISHL`, `ISHR`, `IUSHR`, `INEG`, `IF_ICMPEQ`, and `IF_ICMPNE`.
- **Two-Variable Opaque Predicates & Decoy Switches**: upgrades `bogusJumps` to two-variable live-local ARX/bijection invariants with state-mutating fake loops and upgrades `obfuscateSwitches` decoys to state-mutating re-dispatch paths.
- **Decentralized Class Salts & Inline Int Synthesis**: replaces the central `HashMap<Long, Integer>` salt table in `SaltDispatcherClassGenerator` with nonlinear FNV/SplitMix derivations plus quadratic-masked class keys, and adds optional `ICONST_M1..5` encryption (`encryptSmallInts`) and inline quadratic constant synthesis in `integerEncrypt`.
- **Pipeline Scope & Ordering**: promotes generated helper classes (`Context.transformTargets()`) into the main obfuscation passes, moves `referenceObfuscate` before MBA/flow/virtualization (with private same-class `findSpecial` support), and widens body obfuscation (`cantObfuscateBody`) to cover `main(String[])`, `$` lambdas, post-`super()` `<init>`, and `<clinit>`.

### Fixed
- Encrypted packed string content in `DefaultStringInitializer` instead of storing concatenated substrings in plaintext, and moved AES key/IV unmasking in `AESStringInitializer` into a dedicated helper method.
- Replaced invalid `Character` `LDC` operands in `ReferenceObfuscationClassGenerator` with integer pushes so frame analysis and downstream obfuscation passes process the indy bootstrap class cleanly.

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
