# Contributing to CodePilot Android

Thank you for your interest in improving **CodePilot Android**!

## Development Setup

- **Android Studio:** Ladybug / Meerkat or newer
- **JDK:** 17 (Android Gradle Plugin 9.x)
- **Android SDK:** Compile SDK 36, Min SDK 24

### Build & Run Tests
```bash
./gradlew assembleDebug
./gradlew testDebugUnitTest
```

## Code Quality Standards

CodePilot enforces strict engineering hygiene across the entire Kotlin codebase:
1. **Null & Concurrency Safety:** No `!!` non-null assertions, no `GlobalScope`, no `runBlocking`, and no `Thread.sleep` in production code.
2. **Security First:** Never log or persist API keys, tokens, or credentials in plaintext. Route all secrets through `KeystoreVault` / `SecretStore` and scrub outputs with `SecretRedactor`.
3. **Database Migrations:** Never enable `fallbackToDestructiveMigration()` in `CodePilotDatabase.kt`. Any Room schema change requires a version bump and an explicit `Migration` with a unit test.
4. **Tests:** Every bug fix or new feature should include focused unit/Robolectric tests in `app/src/test/`.

## Pull Request Process

1. Fork the repository and create a feature branch (`git checkout -b feat/my-feature`).
2. Keep PRs focused and well-scoped.
3. Ensure `./gradlew testDebugUnitTest` passes locally.
4. Open a PR describing the change, motivation, and screenshots (for UI changes).
