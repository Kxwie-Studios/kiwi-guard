# Changelog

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
