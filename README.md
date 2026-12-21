<picture>
  <source media="(prefers-color-scheme: dark)" srcset="./docs/banner-dark.svg">
  <source media="(prefers-color-scheme: light)" srcset="./docs/banner-light.svg">
  <img alt="KxwieGuard v2.0.0 — Java 21+ Bytecode Obfuscator" src="./docs/banner-dark.svg" width="100%">
</picture>

<p>
  <a href="https://github.com/Kxwie-Studios/kxwieguard/actions"><img alt="CI" src="https://img.shields.io/github/actions/workflow/status/Kxwie-Studios/kxwieguard/ci.yml?branch=main&style=flat-square&label=CI&labelColor=141619&color=4ea87e"></a>
  <a href="https://github.com/Kxwie-Studios/kxwieguard/releases/latest"><img alt="Release" src="https://img.shields.io/github/v/release/Kxwie-Studios/kxwieguard?style=flat-square&label=RELEASE&labelColor=141619&color=d96b43"></a>
  <img alt="Java 21+" src="https://img.shields.io/badge/JAVA-21%2B-24272d?style=flat-square&labelColor=141619">
  <a href="./LICENSE"><img alt="License MIT" src="https://img.shields.io/badge/LICENSE-MIT-24272d?style=flat-square&labelColor=141619"></a>
</p>

Java bytecode obfuscator targeting Java 21+ built on ASM 9. It reads a compiled JAR alongside its dependency classpath, executes a configurable 20-pass transformation pipeline, optionally verifies every emitted class with ASM `CheckClassAdapter`, and exports a remapped JAR with ProGuard-compatible mappings.

<picture>
  <source media="(prefers-color-scheme: dark)" srcset="./docs/pipeline-dark.svg">
  <source media="(prefers-color-scheme: light)" srcset="./docs/pipeline-light.svg">
  <img alt="KxwieGuard 20-Pass Transformation Pipeline" src="./docs/pipeline-dark.svg" width="100%">
</picture>

Prebuilt shaded JARs are published on [GitHub Releases](https://github.com/Kxwie-Studios/kxwieguard/releases/latest). See [CHANGELOG.md](./CHANGELOG.md) for release notes and [SECURITY.md](./SECURITY.md) for vulnerability disclosure.

## Requirements

- JDK 21 or newer (compiled with `--release 21`, no preview flags required)

## Building

The repository includes the Maven Wrapper, so a local Maven installation is not required:

```bash
# Linux / macOS
./mvnw package

# Windows
.\mvnw.cmd package
```

This runs the JUnit 5 test suite and outputs a shaded JAR at `target/kxwieguard-2.0.0.jar`.

To run tests only (unit tests plus end-to-end compile, obfuscate, ASM bytecode verification, and isolated `URLClassLoader` execution):

```bash
./mvnw test
```

## Usage

Place configuration files inside a `workspace/` directory next to the working directory where you run the JAR:

```text
.
├── kxwieguard-2.0.0.jar
├── in.jar
├── libs/
└── workspace/
    ├── config.json
    ├── exclusions.json
    ├── references.json
    └── initOrder.json
```

Run KxwieGuard from the command line:

```bash
java -jar kxwieguard-2.0.0.jar --config=config.json --exclusions=exclusions.json --references=references.json --verify
```

### CLI Options

| Flag | Required | Description |
| :--- | :---: | :--- |
| `--config=<file>` | Yes | Main JSON config resolved under `workspace/` |
| `--exclusions=<file>` | No | Exclusion/inclusion rules resolved under `workspace/` |
| `--references=<file>` | No | Target patterns for `referenceObfuscate`, resolved under `workspace/` |
| `--initOrder=<file>` | No | Class initialization order pairs for `classSalting`, resolved under `workspace/` |
| `--javaPath=<dir>` | No | Custom JDK home (`jmods/` on Java 9+ or `rt.jar` on Java 8); defaults to the current runtime `jrt:/` |
| `--seed=<long>` | No | Deterministic 64-bit RNG seed for reproducible builds |
| `--verify` | No | Run ASM `CheckClassAdapter` verification on every exported class before completing |
| `--skipUpdateCheck` | No | Skip checking GitHub Releases on startup |

After a run finishes, KxwieGuard exports mappings to both `workspace/mappings/latest.txt` and ProGuard format at `workspace/mappings/proguard.map`.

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
  "transformers": {
    "trim": { "enabled": true, "classes": true, "fields": true, "methods": true },
    "renameFields": { "enabled": true, "preserveRecordNames": true, "prefix": "", "shuffle": true },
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
    "encryptStrings": { "enabled": true, "translateConcat": true, "minLength": 2, "mode": "mixed" },
    "controlFlowFlatten": { "enabled": true, "useSalt": true },
    "controlFlowShuffle": { "enabled": true },
    "bogusJumps": { "enabled": true, "density": 8 },
    "exceptionFlow": { "enabled": true },
    "cleanDeadCode": { "enabled": true },
    "referenceObfuscate": { "enabled": true },
    "stripMetadata": { "enabled": true, "stripSourceFile": true, "stripSignatures": false, "stripInnerClasses": false, "markSynthetic": true }
  }
}
```

### Transformers (Execution Order)

| Key | Settings | Behavior |
| :--- | :--- | :--- |
| `trim` | `classes`, `fields`, `methods` | Removes unreferenced non-hierarchical members and unreferenced empty classes |
| `renameFields` | `preserveRecordNames`, `prefix`, `shuffle` | Renames fields across class hierarchies; optionally updates Java record `ObjectMethods` names |
| `renameMethods` | `prefix`, `shuffle` | Renames methods across inheritance trees, preserving library overrides, record accessors, and `LambdaMetafactory` SAM names |
| `renameClasses` | `prefix`, `randomize`, `widenAccess` | Renames classes, optionally widens package-private access across packages, and updates `MANIFEST.MF` and `fabric.mod.json` |
| `localNames` | — | Clears `LocalVariableTable` and method parameter metadata |
| `lineNumbers` | `remove` | Strips line number tables (`true`) or randomizes line numbers (`false`) |
| `methodSalting` | — | Injects an `int` salt parameter propagated across call sites |
| `classSalting` | `unifyAccess` | Adds per-class runtime salt fields initialized via a chunked dispatcher with dynamic init-order lookup |
| `methodParameterObfuscate` | — | Appends an extra `int` parameter to non-hierarchical methods and rewrites call sites |
| `fixConstants` | — | Moves `ConstantValue` static field initializers into `<clinit>` so later passes can encrypt them |
| `integerEncrypt` | — | Encrypts integer pushes into a class-scoped packed array unpacked at `<clinit>` |
| `obfuscateNumbers` | `longs`, `floats`, `doubles` | Obfuscates `long`, `float`, and `double` constants using salt-coupled XOR masks and raw-bit conversions |
| `encryptStrings` | `translateConcat`, `minLength`, `mode` | Translates `StringConcatFactory` indys to `StringBuilder` and encrypts strings (`mixed`, `default`, `xor`, `aes`) with caller-bound decryptors |
| `controlFlowFlatten` | `useSalt` | Routes blocks with matching stack frames through a `LOOKUPSWITCH` dispatcher |
| `controlFlowShuffle` | — | Reorders basic blocks in methods without try-catch tables and repairs fall-through jumps |
| `bogusJumps` | `density` | Inserts salt-seeded number-theoretic opaque predicate dead branches |
| `exceptionFlow` | — | Attaches bogus `TryCatchBlockNode` ranges backed by out-of-range rethrow handlers |
| `cleanDeadCode` | — | Removes unreachable instructions and prunes dead try-catch entries |
| `referenceObfuscate` | — | Rewrites matched method and field accesses to `invokedynamic` with XOR-encrypted target descriptors |
| `stripMetadata` | `stripSourceFile`, `stripSignatures`, `stripInnerClasses`, `markSynthetic` | Strips debug/identifying attributes and marks obfuscated members `ACC_SYNTHETIC` |

## Exclusions (`workspace/exclusions.json`)

Rules match original internal names (`/` separators). `*` acts as a wildcard, and prefixing a pattern with `!` creates an inclusion override (or a whitelist if only `!` patterns are present in a section).

- Classes: `com/example/MyClass`
- Fields: `com/example/MyClass.myField Ljava/lang/String;`
- Methods: `com/example/MyClass.myMethod(I)V`

```json
{
  "global": {
    "class": [
      "com/example/publicapi/*"
    ]
  },
  "renameClasses": {
    "class": [
      "com/example/KeepName",
      "!com/example/publicapi/InternalOnly"
    ]
  },
  "renameMethods": {
    "method": [
      "com/example/MyApi.entryPoint()V"
    ]
  }
}
```

Both legacy keys (`renameClass`, `renameField`, `renameMethod`, `stringEncrypt`) and transformer config keys (`renameClasses`, `renameFields`, `renameMethods`, `encryptStrings`, `obfuscateNumbers`, `stripMetadata`, `cleanDeadCode`) are accepted.

## Reference Targets (`workspace/references.json`)

Used by `referenceObfuscate` to select which method and field instructions to wrap in `invokedynamic`:

```json
{
  "methods": ["*"],
  "fields": ["*"]
}
```

## Class Init Order (`workspace/initOrder.json`)

Optional `[before, after]` pairs used by `classSalting` when one class is guaranteed to initialize before another:

```json
[
  ["com/example/Bootstrap", "com/example/Service"]
]
```

## Notes

- Keep `computeFrames: true` and `verifyOutput: true` enabled in CI pipelines.
- Exclude classes or methods invoked via reflection, serialization, or external plugin loaders (`trim`, `rename*`, `methodSalting`, `methodParameterObfuscate`).
- Signed input JARs have `META-INF/*.SF`, `*.RSA`, `*.DSA`, and `*.EC` stripped on export because modified bytecode invalidates existing signatures.
