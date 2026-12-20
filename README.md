# KxwieGuard

Java bytecode obfuscator targeting Java 21+ built on ASM 9. It reads a compiled JAR alongside its dependency classpath, runs a configurable multi-pass transformation pipeline, and writes out a remapped and obfuscated JAR with updated manifests and Fabric metadata.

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

This runs the test suite and outputs a shaded JAR at `target/kxwieguard-1.0.0.jar`.

To run tests only (unit tests plus end-to-end compile, obfuscate, ASM `CheckClassAdapter` verification, and isolated `URLClassLoader` execution):

```bash
./mvnw test
```

## Usage

Place configuration files inside a `workspace/` directory next to the working directory where you run the JAR:

```text
.
├── kxwieguard-1.0.0.jar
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
java -jar kxwieguard-1.0.0.jar --config=config.json --exclusions=exclusions.json --references=references.json
```

### CLI Options

| Flag | Required | Description |
| :--- | :---: | :--- |
| `--config=<file>` | Yes | Main JSON config resolved under `workspace/` |
| `--exclusions=<file>` | No | Exclusion/inclusion rules resolved under `workspace/` |
| `--references=<file>` | No | Target patterns for `referenceObfuscate`, resolved under `workspace/` |
| `--initOrder=<file>` | No | Class initialization order pairs for `classSalting`, resolved under `workspace/` |
| `--javaPath=<dir>` | No | Custom JDK home (`jmods/` on Java 9+ or `rt.jar` on Java 8); defaults to the current runtime `jrt:/` |
| `--skipUpdateCheck` | No | Skip checking GitHub Releases on startup |

After a run finishes, KxwieGuard exports class, field, method, and salt mappings to `workspace/mappings/latest.txt`.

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
  "transformers": {
    "trim": { "enabled": true, "classes": true, "fields": true, "methods": true },
    "renameFields": { "enabled": true, "preserveRecordNames": true, "prefix": "", "shuffle": true },
    "renameMethods": { "enabled": true, "prefix": "", "shuffle": true },
    "renameClasses": { "enabled": true, "prefix": "", "randomize": true },
    "localNames": { "enabled": true },
    "lineNumbers": { "enabled": true, "remove": true },
    "methodSalting": { "enabled": true },
    "classSalting": { "enabled": true, "unifyAccess": true },
    "methodParameterObfuscate": { "enabled": true },
    "fixConstants": { "enabled": true },
    "integerEncrypt": { "enabled": true },
    "encryptStrings": { "enabled": true, "translateConcat": true, "minLength": 2 },
    "controlFlowFlatten": { "enabled": true, "useSalt": true },
    "controlFlowShuffle": { "enabled": true },
    "bogusJumps": { "enabled": true },
    "exceptionFlow": { "enabled": true },
    "cleanDeadCode": { "enabled": true },
    "referenceObfuscate": { "enabled": true }
  }
}
```

### Transformers (Execution Order)

| Key | Settings | Behavior |
| :--- | :--- | :--- |
| `trim` | `classes`, `fields`, `methods` | Removes unreferenced private/non-hierarchical members and unreferenced empty classes |
| `renameFields` | `preserveRecordNames`, `prefix`, `shuffle` | Renames fields across class hierarchies; optionally updates Java record `ObjectMethods` names |
| `renameMethods` | `prefix`, `shuffle` | Renames methods across inheritance trees, preserving library overrides, record accessors, and `LambdaMetafactory` SAM names |
| `renameClasses` | `prefix`, `randomize` | Renames classes and updates `META-INF/MANIFEST.MF` and `fabric.mod.json` entrypoints |
| `localNames` | — | Clears `LocalVariableTable` and method parameter metadata |
| `lineNumbers` | `remove` | Strips line number tables (`true`) or randomizes line numbers (`false`) |
| `methodSalting` | — | Injects an `int` salt parameter propagated across call sites |
| `classSalting` | `unifyAccess` | Adds per-class runtime salt fields initialized via a generated dispatcher |
| `methodParameterObfuscate` | — | Appends an extra `int` parameter to non-hierarchical methods and updates call sites |
| `fixConstants` | — | Moves `ConstantValue` static field initializers into `<clinit>` so later passes can encrypt them |
| `integerEncrypt` | — | Encrypts integer pushes into a class-scoped packed array unpacked at `<clinit>` |
| `encryptStrings` | `translateConcat`, `minLength` | Translates `StringConcatFactory` indys to `StringBuilder` and encrypts string constants with caller-bound decryptors |
| `controlFlowFlatten` | `useSalt` | Routes blocks with matching stack frames through a `LOOKUPSWITCH` dispatcher |
| `controlFlowShuffle` | — | Reorders basic blocks in methods without try-catch tables and repairs fall-through jumps |
| `bogusJumps` | — | Inserts opaque `x ^ x != 0` dead branches |
| `exceptionFlow` | — | Attaches bogus `TryCatchBlockNode` ranges backed by rethrow handlers |
| `cleanDeadCode` | — | Removes unreachable instructions and prunes dead try-catch entries |
| `referenceObfuscate` | — | Rewrites matched method and field accesses to `invokedynamic` with XOR-encrypted target descriptors |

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

Both legacy keys (`renameClass`, `renameField`, `renameMethod`, `stringEncrypt`) and transformer config keys (`renameClasses`, `renameFields`, `renameMethods`, `encryptStrings`, `cleanDeadCode`) are accepted.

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

- Keep `computeFrames: true` enabled unless you have a specific reason to disable stack map recomputation.
- Exclude classes or methods invoked via reflection, serialization, or external plugin loaders (`trim`, `rename*`, `methodSalting`, `methodParameterObfuscate`).
- Signed input JARs have `META-INF/*.SF`, `*.RSA`, `*.DSA`, and `*.EC` stripped on export because modified bytecode invalidates existing signatures.
