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
    26-pass bytecode obfuscator with hierarchy-aware renaming, ephemeral <code>StackWalker</code> string decryption, static constant array shielding, aliased-memory quadratic MBA arithmetic, input-entangled rolling-key control-flow flattening, live stackless trap dispatch, hashed anti-agent guards, and a per-build encoded-domain whitebox register Mini-VM virtualizer. Keeps Fabric, Quilt, NeoForge, and Mixin metadata intact, verifies output with ASM <code>CheckClassAdapter</code>, and ships a ProGuard stack-trace retracer.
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

This runs the JUnit 5 test suite (including end-to-end Snake JAR simulation, Fabric/Quilt/Mixin/Forge/NeoForge/SPI mod verification, virtualized Feistel keygen tests, and Java 17+ `sealed`/`record`/Multi-Release/serialization checks) and outputs a shaded JAR at `target/kiwi-guard-3.4.0.jar`.

```bash
./mvnw test
```

## Usage

### Direct CLI Mode (no config file required)

```bash
java -jar kiwi-guard-3.4.0.jar --in=app.jar --out=app-obf.jar --preset=strong --mapOut=proguard.map --verify
java -jar kiwi-guard-3.4.0.jar --in=app.jar --out=app-max.jar --preset=max --verify
java -jar kiwi-guard-3.4.0.jar --retrace=proguard.map --trace=crash.log
```

Available presets: `standard` (default), `strong` (adds anti-agent guards and aggressive overloading), `mod` (Fabric/Quilt/Mixin/Forge safe), and `max` (enables bytecode virtualization, static array shielding, method merging, live trap dispatch, anti-agent guards, density-1 quadratic MBA, and rolling-key flattening).

### Workspace Config Mode

Generate a starter `workspace/config.json` and `workspace/exclusions.json`, or edit your own:

```bash
java -jar kiwi-guard-3.4.0.jar --init
java -jar kiwi-guard-3.4.0.jar --config=config.json --exclusions=exclusions.json --references=references.json --verify
```

### CLI Options

| Flag | Required | Description |
| :--- | :---: | :--- |
| `--in=<jar>` / `--out=<jar>` | Alt | Direct CLI mode (obfuscates without authoring `config.json`) |
| `--preset=<name>` | No | Direct mode preset: `standard`, `strong`, `mod`, or `max` |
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
    "localNames": { "enabled": true, "multiplexSlots": true },
    "lineNumbers": { "enabled": true, "remove": true },
    "methodMerge": { "enabled": true, "packErased": true },
    "methodSalting": { "enabled": true },
    "classSalting": { "enabled": true, "unifyAccess": true },
    "methodParameterObfuscate": { "enabled": true },
    "fixConstants": { "enabled": true },
    "staticArrayShield": { "enabled": true },
    "integerEncrypt": { "enabled": true, "encryptSmallInts": false, "inlineSynthesis": true },
    "obfuscateNumbers": { "enabled": true, "longs": true, "floats": true, "doubles": true },
    "encryptStrings": { "enabled": true, "translateConcat": true, "minLength": 2, "mode": "mixed", "useCondy": true, "ephemeralStrings": true },
    "referenceObfuscate": { "enabled": true, "autoTargetInternal": false },
    "virtualize": { "enabled": false, "classRegex": ".*", "methodRegex": ".*", "annotationsOnly": false, "maxMethods": 64, "minInsns": 12 },
    "bogusJumps": { "enabled": true, "density": 8 },
    "obfuscateArithmetic": { "enabled": true, "density": 2, "longs": true, "nested": true, "iinc": true, "quadratic": true, "threeVar": true, "extendedOps": true },
    "obfuscateSwitches": { "enabled": true, "decoys": 3 },
    "controlFlowFlatten": { "enabled": true, "useSalt": true, "decoys": 6 },
    "controlFlowShuffle": { "enabled": true },
    "exceptionFlow": { "enabled": true, "maxTransitions": 5 },
    "antiAgent": { "enabled": false },
    "cleanDeadCode": { "enabled": true },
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
| `renameClasses` | `prefix`, `randomize`, `widenAccess` | Renames classes while preserving bidirectional `NestHost`/`NestMembers` and Java 17+ `sealed`/`PermittedSubclasses` package affinity, skips `module-info.class`, widens access safely, and remaps `MANIFEST.MF`, `fabric.mod.json`, `quilt.mod.json`, and `META-INF/services/*` |
| `localNames` | `multiplexSlots` | Clears `LocalVariableTable` and parameter metadata, and multiplexes disjoint single-word local slots across types |
| `lineNumbers` | `remove` | Strips line number tables (`true`) or randomizes line numbers (`false`) |
| `methodMerge` | `packErased` | Merges eligible `private static` methods into encrypted `LOOKUPSWITCH` dispatchers |
| `methodSalting` | none | Injects an `int` salt parameter propagated across call sites while preserving serialization hooks and record accessors |
| `classSalting` | `unifyAccess` | Adds per-class runtime salt fields derived via nonlinear FNV/SplitMix helpers and quadratic-masked class keys |
| `methodParameterObfuscate` | none | Appends an actively checked `int` parameter bound to call sites via salt masks |
| `fixConstants` | none | Moves `ConstantValue` static field initializers into `<clinit>` so later passes can encrypt them |
| `staticArrayShield` | none | Deletes read-only non-escaping `static final int[]` and `byte[]` fields and serves elements through a permuted SplitMix64 oracle |
| `integerEncrypt` | `encryptSmallInts`, `inlineSynthesis` | Synthesizes integer constants via quadratic permutation polynomials and encrypted class-scoped pools |
| `obfuscateNumbers` | `longs`, `floats`, `doubles` | Obfuscates `long`, `float`, and `double` constants using salt-coupled XOR masks and raw-bit conversions |
| `encryptStrings` | `translateConcat`, `minLength`, `mode`, `useCondy`, `ephemeralStrings` | Translates `StringConcatFactory` indys and encrypts strings (`mixed`, `ephemeral`, `stackwalker`, `default`, `xor`, `aes`, `condy`) with zero global caches or `.intern()` by default and `StackWalker`-bound ephemeral decryption |
| `referenceObfuscate` | `autoTargetInternal` | Rewrites matched (or auto-targeted internal) safe method and field accesses (including same-class private methods) to `invokedynamic` with stream-encrypted target descriptors |
| `virtualize` | `classRegex`, `methodRegex`, `annotationsOnly`, `maxMethods`, `minInsns` | Compiles matched or `@KiwiVirtualize`-annotated methods into a per-build randomized register-based Mini-VM whose interpreter is itself obfuscated by downstream MBA and CFF passes |
| `bogusJumps` | `density` | Inserts 2-share 256-byte static S-box SPN opaque predicates (`OpaqueSBoxClassGenerator`) coupled to live locals and routed to state-mutating fake paths |
| `obfuscateArithmetic` | `density`, `longs`, `nested`, `iinc`, `quadratic`, `threeVar`, `extendedOps` | Rewrites `int`/`long` arithmetic, shifts, `IMUL`, `INEG`, `IINC`, and `IF_ICMPEQ`/`IF_ICMPNE` using `int[4]` array-bounced 3-variable MBA and XorShift-wrapped 32/64-bit quadratic permutation polynomials |
| `obfuscateSwitches` | `decoys` | Rewrites `TABLESWITCH`/`LOOKUPSWITCH` tables into salted bijective `(v * oddMul) ^ mask` `LOOKUPSWITCH` tables with state-mutating decoys |
| `controlFlowFlatten` | `useSalt`, `decoys` | Normalizes locals, spills cross-block stack values, and routes control-flow edges through a rolling-key nonlinear `LOOKUPSWITCH` dispatcher with state-mutating decoys |
| `controlFlowShuffle` | none | Reorders basic blocks in methods without try-catch tables and repairs fall-through jumps |
| `exceptionFlow` | `maxTransitions` | Converts selected transitions into stackless custom `RuntimeException` throws inside overlapping `try` ranges caught by a shared `catch` dispatcher |
| `antiAgent` | none | Injects build-salted polynomial hash checks over JVM input arguments into `<clinit>` and `main` to block `-javaagent`, `-agentlib:`, `-agentpath`, `-xrunjdwp:`, and `-xdebug` (enabled in `strong` and `max`) |
| `cleanDeadCode` | none | Removes unreachable instructions and prunes dead try-catch entries |
| `stripMetadata` | `stripSourceFile`, `stripSignatures`, `stripInnerClasses`, `markSynthetic` | Strips debug/identifying attributes and marks obfuscated members `ACC_SYNTHETIC` |

## Framework & Mod Protection (`autoProtectFrameworks`)

Enabled by default (`"autoProtectFrameworks": true`), Kiwi Guard automatically safeguards:

- **Fabric, Quilt & SpongePowered Mixin**: reads `fabric.mod.json`, `quilt.mod.json`, and `*.mixins.json` configs, remaps entrypoint classes, protects `onInitialize*` / `::method` signatures, and prevents transforming `@Mixin` classes (including nested `$*` inner classes) or `@Shadow`/`@Inject`/`@Redirect`/`@Overwrite`/`@Accessor`/`@Invoker` targets.
- **Forge & NeoForge**: reads `MANIFEST.MF` `MixinConfigs`, `META-INF/mods.toml`, and `META-INF/neoforge.mods.toml`, and protects `@Mod`, `@EventBusSubscriber`, and `@SubscribeEvent` classes and handlers.
- **Java SPI, Agents & Runnable JARs**: remaps `META-INF/services/*` service provider files (protecting Java 9+ static `provider()` methods) and `META-INF/MANIFEST.MF` `Main-Class`/`Premain-Class`/`Agent-Class`/`Launcher-Agent-Class` attributes (protecting `premain`/`agentmain` signatures).

## License

MIT, see [LICENSE](LICENSE).
