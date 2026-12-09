# Testing & Verification Strategy

## Android Gradle Build & CI (`.github/workflows/android-ci.yml`)
- **JDK**: 17 (Temurin)
- **Android SDK**: `compileSdk = 36`, `minSdk = 26`, `targetSdk = 36`, AGP `9.1.1`, Kotlin `2.2.10`, Gradle `9.3.1`
- **Commands**:
  - `./gradlew tasks --all` (Gradle configuration validation)
  - `./gradlew assembleDebug` (Kotlin compilation & APK packaging)
  - `./gradlew testDebugUnitTest` (JUnit 4 + Robolectric 4.16.1 + Compose UI tests)
  - `./gradlew lintDebug` (Android Lint)

## Key JVM / Robolectric Test Suites (`app/src/test/java/com/vsultra/app/`)
- `SelfEvolutionAndParityTest.kt`: Core skill protection, `VerificationStatus` (`SCHEMA_VALIDATED`, `TESTS_PASSED`, `TESTS_FAILED`), external knowledge prompt-injection & human-review gating, real mock-HTTP `GitHubKnowledgeEngine` + `KnowledgeRefreshScheduler` ETag `304` caching & partial failure isolation, terminal `requiresConfirmation` enforcement, bidirectional sync deletion tombstones, and `OfficialVsCodeInstaller` URI/host checks.
- `OfficialVsCodeLaunchTest.kt`: Official VS Code installer download/extraction, Tar-Slip blocking, and workbench launch verification.
- `VsUltraCoreTests.kt`: Path traversal blocking, bidirectional sync, Spring checkpoint recovery, loopback HTTP server, `CommandSafetyValidator`, and Owner security / separated backups.
- `GitHubKnowledgeEngineTest.kt`, `AutonomousCodingAgentTest.kt`, `MultiProviderAiRouterTest.kt`, `MainActivityNavigationTest.kt`, `VsCodeWorkspaceHubTest.kt`.

## Portable Offline Robolectric Configuration
`app/build.gradle.kts` does not hardcode `/home/appuser/.m2/repository`. To run Robolectric offline in air-gapped environments, pass `-Probolectric.offline=true -Probolectric.dependency.dir=<dir>` (or `ROBOLECTRIC_OFFLINE=true` and `ROBOLECTRIC_DEPENDENCY_DIR`).
