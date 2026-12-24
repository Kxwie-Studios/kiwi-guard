# Changelog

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
