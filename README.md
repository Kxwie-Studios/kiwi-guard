<div align="center">
  <img src="./logo.svg" width="80" height="80" alt="Kiwi Guard logo" />
  <h1>Kiwi Guard</h1>
  <p><strong>Java 17+ bytecode obfuscator built on ASM 9</strong></p>
  <p>
    <a href="https://github.com/Kxwie-Studios/kiwi-guard/releases/latest"><img src="https://img.shields.io/github/v/release/Kxwie-Studios/kiwi-guard?style=flat-square" alt="Release" /></a>
    <a href="https://github.com/Kxwie-Studios/kiwi-guard/actions"><img src="https://img.shields.io/github/actions/workflow/status/Kxwie-Studios/kiwi-guard/ci.yml?branch=main&style=flat-square" alt="CI" /></a>
    <a href="#requirements"><img src="https://img.shields.io/badge/Java-17%2B-informational?style=flat-square" alt="Java 17+" /></a>
    <a href="./LICENSE"><img src="https://img.shields.io/badge/license-MIT-lightgrey?style=flat-square" alt="License: MIT" /></a>
  </p>
  <p>
    22-pass bytecode obfuscator with hierarchy-aware renaming, ConstantDynamic strings, MBA arithmetic, bijective switches, and control-flow flattening. Keeps Fabric, Quilt, NeoForge, and Mixin metadata intact, verifies output with ASM <code>CheckClassAdapter</code>, and ships a ProGuard stack-trace retracer.
  </p>
  <p>
    <a href="https://github.com/Kxwie-Studios/kiwi-guard/releases/latest">Releases</a> ·
    <a href="./CHANGELOG.md">Changelog</a> ·
    <a href="./SECURITY.md">Security</a> ·
    <a href="https://github.com/Kxwie-Studios/kiwi-native">Kiwi Native</a>
  </p>
</div>

## Requirements

- JDK 17 or newer (compiled with `--release 17`, supports obfuscating bytecode up to JDK 25 via ASM 9.9.1)

## Building

The repository includes the Maven Wrapper, so a local Maven installation is not required:

```bash
# Linux / macOS
./mvnw package

# Windows
.\mvnw.cmd package
```

This runs the JUnit 5 test suite (including end-to-end Snake JAR simulation, Fabric/Quilt/Mixin/Forge/NeoForge/SPI mod verification, and Java 17+ `sealed`/`record`/Multi-Release/serialization checks) and outputs a shaded JAR at `target/kiwi-guard-2.6.0.jar`.

```bash
./mvnw test
```

## Usage

### Direct CLI Mode (no config file required)

```bash
java -jar kiwi-guard-2.6.0.jar --in=app.jar --out=app-obf.jar --preset=strong --mapOut=proguard.map --verify
java -jar kiwi-guard-2.6.0.jar --retrace=proguard.map --trace=crash.log
```

Available presets: `standard` (default), `strong`, and `mod` (Fabric/Quilt/Mixin/Forge safe).

### Workspace Config Mode

Generate a starter `workspace/config.json` and `workspace/exclusions.json`, or edit your own:

```bash
java -jar kiwi-guard-2.6.0.jar --init
java -jar kiwi-guard-2.6.0.jar --config=config.json --exclusions=exclusions.json --references=references.json --verify
```

### CLI Options

| Flag | Required | Description |
| :--- | :---: | :--- |
| `--in=<jar>` / `--out=<jar>` | Alt | Direct CLI mode (obfuscates without authoring `config.json`) |
| `--preset=<name>` | No | Direct mode preset: `standard`, `strong`, or `mod` |
| `--libs=<dir>` | No | Optional library directory for direct CLI mode |
| `--init` | No | Generates starter `workspace/config.json` and `workspace/exclusions.json` |
| `--config=<file>` | Alt | Main JSON config resolved under `workspace/` |
| `--exclusions=<file>` | No | Exclusion/inclusion rules resolved under `workspace/` |
| `--references=<file>` | No | Target patterns for `referenceObfuscate`, resolved under `workspace/` |
| `--initOrder=<file>` | No | Class initialization order pairs for `classSalting`, resolved under `workspace/` |
| `--javaPath=<dir>` | No | Custom JDK home (`jmods/` on Java 9+ or `rt.jar` on Java 8); defaults to the current runtime `jrt:/` |
| `--seed=<long>` | No | Deterministic 64-bit RNG seed for reproducible builds |
| `--mapOut=<path>` | No | Custom output path for ProGuard mapping export |
| `--retrace=<map>` | Alt | Deobfuscate stack traces from `--trace=<file>` or stdin using a ProGuard map |
| `--verify` | No | Run ASM `CheckClassAdapter` verification on every exported class before completing |
| `--skipUpdateCheck` | No | Skip checking GitHub Releases on startup |
| `-V`, `--version` / `-h`, `--help` | No | Print version or CLI usage |

After a run finishes, Kiwi Guard exports mappings to both `workspace/mappings/latest.txt` and ProGuard format at `workspace/mappings/proguard.map`.

## Configuration (`workspace/config.json`)

`in`, `out`, and `libs` are resolved relative to the current working directory.

```json
{
  "in": "in.jar",
  "out": "out.jar",
  "libs": "libs/",
  "dictionary": "abcdefghijklmnopqrstuvwxyzABCDEFGHIJKLMNOPQRSTUVWXYZ",
  "computeFrames": true,
  "watermark": "",
  "aggressiveOverload": true,
  "verifyOutput": true,
  "autoProtectFrameworks": true,
  "transformers": {
    "trim": { "enabled": true, "classes": true, "fields": true, "methods": true },
    "renameFields": { "enabled": true, "preserveRecordNames": true, "renameEnumConstants": false, "prefix": "", "shuffle": true },
    "renameMethods": { "enabled": true, "prefix": "", "shuffle": true },
    "renameClasses": { "enabled": true, "prefix": "", "randomize": true, "widenAccess": true },
    "localNames": { "enabled": true },
    "lineNumbers": { "enabled": true, "remove": true },
    "methodSalting": { "enabled": true },
    "classSalting": { "enabled": true, "unifyAccess": true },
    "methodParameterObfuscate": { "enabled": true },
    "fixConstants": { "enabled": true },
    "integerEncrypt": { "enabled": true },
    "obfuscateNumbers": { "enabled": true, "longs": true, "floats": true, "doubles": true },
    "encryptStrings": { "enabled": true, "translateConcat": true, "minLength": 2, "mode": "mixed", "useCondy": true },
    "obfuscateArithmetic": { "enabled": true, "density": 2, "longs": true, "nested": true, "iinc": true },
    "obfuscateSwitches": { "enabled": true, "decoys": 2 },
    "controlFlowFlatten": { "enabled": true, "useSalt": true },
    "controlFlowShuffle": { "enabled": true },
    "bogusJumps": { "enabled": true, "density": 8 },
    "exceptionFlow": { "enabled": true },
    "cleanDeadCode": { "enabled": true },
    "referenceObfuscate": { "enabled": true, "autoTargetInternal": false },
    "stripMetadata": { "enabled": true, "stripSourceFile": true, "stripSignatures": false, "stripInnerClasses": false, "markSynthetic": true }
  }
}
```

### Transformers (Execution Order)

| Key | Settings | Behavior |
| :--- | :--- | :--- |
| `trim` | `classes`, `fields`, `methods` | Removes unreferenced non-hierarchical members and unreferenced empty classes |
| `renameFields` | `preserveRecordNames`, `renameEnumConstants`, `prefix`, `shuffle` | Renames fields across class hierarchies; preserves Java record names and `ACC_ENUM` constants by default |
| `renameMethods` | `prefix`, `shuffle` | Renames methods across inheritance trees, preserving library overrides, record accessors, and `LambdaMetafactory` SAM names |
| `renameClasses` | `prefix`, `randomize`, `widenAccess` | Renames classes while preserving bidirectional `NestHost`/`NestMembers` and Java 17+ `sealed`/`PermittedSubclasses` package affinity, skips `module-info.class`, widens access safely, and remaps `MANIFEST.MF`, `fabric.mod.json`, and `META-INF/services/*` |
| `localNames` | none | Clears `LocalVariableTable` and method parameter metadata |
| `lineNumbers` | `remove` | Strips line number tables (`true`) or randomizes line numbers (`false`) |
| `methodSalting` | none | Injects an `int` salt parameter propagated across call sites while preserving serialization hooks and record accessors |
| `classSalting` | `unifyAccess` | Adds per-class runtime salt fields initialized via a chunked dispatcher with dynamic init-order lookup |
| `methodParameterObfuscate` | none | Appends an actively checked `int` parameter bound to call sites via salt masks |
| `fixConstants` | none | Moves `ConstantValue` static field initializers into `<clinit>` so later passes can encrypt them |
| `integerEncrypt` | none | Encrypts integer pushes into a class-scoped packed array unpacked at `<clinit>` |
| `obfuscateNumbers` | `longs`, `floats`, `doubles` | Obfuscates `long`, `float`, and `double` constants using salt-coupled XOR masks and raw-bit conversions |
| `encryptStrings` | `translateConcat`, `minLength`, `mode`, `useCondy` | Translates `StringConcatFactory` indys and encrypts strings (`mixed`, `default`, `xor`, `aes`, `condy`) with cached caller-bound decryptors, Java 11+ `ConstantDynamic` loading, and salt-masked AES key/IV reconstruction |
| `obfuscateArithmetic` | `density`, `longs`, `nested`, `iinc` | Rewrites `int`/`long` bitwise/arithmetic ops and `IINC` into bit-exact nested & affine Mixed Boolean-Arithmetic (MBA) identities |
| `obfuscateSwitches` | `decoys` | Rewrites `TABLESWITCH`/`LOOKUPSWITCH` tables into salted bijective `(v * oddMul) ^ mask` `LOOKUPSWITCH` tables with decoy trampolines |
| `controlFlowFlatten` | `useSalt` | Routes blocks with matching stack frames through a `LOOKUPSWITCH` dispatcher |
| `controlFlowShuffle` | none | Reorders basic blocks in methods without try-catch tables and repairs fall-through jumps |
| `bogusJumps` | `density` | Inserts salt- or live-local-seeded opaque predicates with diverging `IllegalStateException` dead traps |
| `exceptionFlow` | none | Attaches bogus `TryCatchBlockNode` ranges backed by out-of-range rethrow handlers |
| `cleanDeadCode` | none | Removes unreachable instructions and prunes dead try-catch entries |
| `referenceObfuscate` | `autoTargetInternal` | Rewrites matched (or auto-targeted internal) safe method and field accesses to `invokedynamic` with XOR-encrypted target descriptors |
| `stripMetadata` | `stripSourceFile`, `stripSignatures`, `stripInnerClasses`, `markSynthetic` | Strips debug/identifying attributes and marks obfuscated members `ACC_SYNTHETIC` |

## Benchmark

Measured with `python scripts/benchmark.py` (2,000,000 iterations of a switch + arithmetic + string workload on JDK 21, verified with `--verify` and matching output checksum across all presets):

| Preset | Output JAR | Throughput | Obfuscate + Verify |
| :--- | :---: | :---: | :---: |
| `baseline` | 1,433 B | 2.81 ns/op | - |
| `mod` | 3,143 B | 5.86 ns/op | 220 ms |
| `standard` | 4,704 B | 9.07 ns/op | 247 ms |
| `strong` | 6,979 B | 10.02 ns/op | 283 ms |

## Framework & Mod Protection (`autoProtectFrameworks`)

Enabled by default (`"autoProtectFrameworks": true`), Kiwi Guard automatically safeguards:

- **Fabric, Quilt & SpongePowered Mixin**: reads `fabric.mod.json`, `quilt.mod.json`, and `*.mixins.json` configs, remaps entrypoint classes, protects `onInitialize*` / `::method` signatures, and prevents transforming `@Mixin` classes (including nested `$*` inner classes) or `@Shadow`/`@Inject`/`@Redirect`/`@Overwrite`/`@Accessor`/`@Invoker` targets.
- **Forge & NeoForge**: reads `MANIFEST.MF` `MixinConfigs`, `META-INF/mods.toml`, and `META-INF/neoforge.mods.toml`, and protects `@Mod`, `@EventBusSubscriber`, and `@SubscribeEvent` classes and handlers.
- **Java SPI, Agents & Runnable JARs**: remaps `META-INF/services/*` service provider files (protecting Java 9+ static `provider()` methods) and `META-INF/MANIFEST.MF` `Main-Class`/`Premain-Class`/`Agent-Class`/`Launcher-Agent-Class` attributes (protecting `premain`/`agentmain` signatures).

## License

MIT, see [LICENSE](LICENSE).
