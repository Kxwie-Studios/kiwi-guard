# Changelog

## v2.0.0

### Added
- `NumberObfuscationTransformer` (`obfuscateNumbers`) to obfuscate `long`, `float`, and `double` constants using salt-coupled XOR masks and exact bit-preserving conversions.
- `MetadataStripTransformer` (`stripMetadata`) to strip `SourceFile`/`SourceDebugExtension`, optional generic `Signature` and inner-class attributes, and mark obfuscated members `ACC_SYNTHETIC`.
- AES-256-CBC string initializer (`AESStringInitializer`) integrated into `encryptStrings` with a configurable `mode` (`mixed`, `default`, `xor`, `aes`).
- Salt-seeded number-theoretic opaque predicates and configurable `density` in `BogusJumpTransformer`.
- Automatic cross-package access widening (`widenAccess`) in `ClassRenameTransformer`.
- Built-in post-export ASM bytecode verification (`--verify` CLI flag and `verifyOutput` config setting).
- Deterministic build seeding (`--seed=<long>` CLI flag and `seed` config setting).
- ProGuard-compatible mapping export (`workspace/mappings/proguard.map`) alongside `workspace/mappings/latest.txt`.
- Apache Maven Wrapper (`mvnw` / `mvnw.cmd`), GitHub Actions CI matrix (JDK 21 & 25), and a JUnit 5 unit + end-to-end bytecode execution test suite.

### Changed
- Removed Java 21 `--enable-preview` requirement by replacing unnamed `_` variables; shaded JAR runs on JDK 21+ with no preview flags.
- Chunked `SaltDispatcherClassGenerator` class salt initialization (500 classes per helper) and replaced hardcoded stack-trace indices in ordered salt retrieval with dynamic frame scanning.
- Switched `ReferenceObfuscationTransformer` descriptor delimiter to ASCII Unit Separator (`0x1F`) and restricted call-site characters to valid JVM identifiers.
- Updated `UpdateChecker` to query `Kxwie-Studios/kxwieguard` with `User-Agent` and timeouts, and added `--skipUpdateCheck`.

### Fixed
- Shifted `MethodSalt` local indices inside `JMethod.allocParameter` so `ClassSaltTransformer` + `MethodParameterObfuscationTransformer` no longer corrupt downstream salt reads.
- Moved `ExceptionFlowTransformer` handlers outside enclosing `try-catch-finally` ranges to eliminate `VerifyError` frame mismatches.
- Tracked `LambdaMetafactory` SAM methods and field `Handle`s in `ReferenceGraph` to prevent breaking lambdas and Java records.
- Fixed `ASMUtils.translateConcatenation` for primitive/object arrays, primitive BSM constants, and multi-argument `maxLocals`.
- Fixed `SimpleHierarchy.commonSuperClass` interface equality, assignability, and mixed-dimension/primitive array merging.
- Fixed `Exclusions` `!` inclusion rules when multiple rules are configured, and added canonical transformer key aliases.
- Fixed `ResourceHandler` manifest ordering (`META-INF/MANIFEST.MF` written first), stale JAR signature stripping, nested JAR preservation, and `fabric.mod.json` handling.

## v1.0.0

- Initial release with renaming, salting, constant/string/integer encryption, control flow flattening/shuffling, bogus jumps, exception flow, dead code cleanup, and `invokedynamic` reference obfuscation.
