# AGENTS.md: Redirect for Android

## 1. App, Workspace Fence & Reference Docs

Redirect (`me.azraftaohid.redirect`) is a single-module (`:app`) Kotlin/Compose REST client for a self-hosted URL shortener.
It is online-only and English-only. Excluded: Hilt/Koin/KSP, Room/DataStore, Tink, Detekt, Konsist/ArchUnit, MockWebServer.

- **Fence:** create and edit files ONLY inside `~/project/redirect-android`.
  The one exception is the Clean check's temporary clone (§2), which goes outside the repo and is deleted afterwards.
- `~/project/redirect` is the backend: a read-only API contract reference. Never write, format, build, or run git in it.
- **`cd ~/project/redirect-android` before every `git` or `./gradlew` command.** The workspace may open in the backend repo.
- On-demand references (read them, do not copy their prose here or into code comments):
  - `docs/TARGET_BLUEPRINT.md`: the target design. Cite it by `§` number. Owner decisions D1–D27 are in its §0.
  - `docs/MIGRATION.md`: the 7-step order and per-step checklists. Work on one step at a time.
  - `docs/AUDIT_REPORT.md`: the findings and the original owner answers (D1–D10).

## 2. Build Gates & Host Rules

These are the operative gate definitions. Other docs refer to them by tier name.
Blueprint §7.0 holds the same commands. If the two ever differ, follow this file and fix §7.0.

| Tier | Command | When | Warm | Cold |
| :--- | :--- | :--- | :--- | :--- |
| **Fast loop** | `./gradlew :app:spotlessApply` first, then **one** of `./gradlew :app:compileDebugUnitTestKotlin` (compile check) or `./gradlew :app:testDebugUnitTest --tests '<fqcn>'` (compiles itself) | While iterating | ~4–15s each | — |
| **Commit gate** | `./gradlew --continue :app:spotlessCheck :app:lintDebug :app:testDebugUnitTest :app:assembleDebug` | Before **every** commit | ~67s after a main-source edit; ~4s no-op | — |
| **Full gate** | `./gradlew --continue :app:spotlessCheck :app:lintDebug :app:testDebugUnitTest :app:assembleDebug :app:compileDebugAndroidTestKotlin :app:assembleRelease` | End of every MIGRATION step, **and** any commit touching a trigger below | ~3m12s* | ~6m45s* |
| **Clean check** | `D=$(mktemp -d) && git clone ~/project/redirect-android "$D/r" && cd "$D/r"`; run the exact Full gate command plus `--no-build-cache` and nothing else; then `./gradlew clean`, `cd ~/project/redirect-android`, `rm -rf "$D"` | End of every MIGRATION step | — | ≈ cold full gate |

Full-gate triggers: build scripts, `gradle.properties`, `gradle/libs.versions.toml`, dependencies, `AndroidManifest.xml`,
`proguard-rules.pro`, anything under `res/` or `app/src/androidTest/`, `@Serializable` nav routes, reflection.
\* Measured before `:app:compileDebugAndroidTestKotlin` was added (owner-approved: it is the only gate that compiles `androidTest`).

Known heavy tasks: `minifyReleaseWithR8` 180–206s, `lintAnalyzeDebug` 60–110s warm / ~250s cold, `testDebugUnitTest` 20–35s.
A run far outside these ranges is a regression to investigate. Do not accept it as normal.

- **Never run `spotlessApply` in the same invocation as a compile, lint, or test task.**
  Nothing orders it first, and with configuration cache Gradle runs same-project tasks in parallel.
- **Not yet available:** `./gradlew` until MIGRATION Step 1 generates it (until then, use the cached
  `~/.gradle/wrapper/dists/gradle-9.3.1-bin/*/gradle-9.3.1/bin/gradle`, only to generate the wrapper);
  `:app:spotlessApply`/`:app:spotlessCheck` until Step 2; the blueprint §7.2 lint block until Step 3.
  `docs/MIGRATION.md` lists the only allowed gate deltas.
- **Clean check:** clone the local repo path, never `origin` (the clone must get the current local branch; `origin` lags).
  It sees only committed state, so commit first. It keeps the gate's own `--continue`; add no flag but `--no-build-cache`.
  If it passes only with an extra flag or a `clean` first, report that as a deviation. Do not call the step done.
- `--continue` is part of the gate commands so that one run reports every failure.
  Fix formatting with `spotlessApply` in the fast loop. Do not re-run a gate to discover formatting errors.
- **Long runs:** let a Full gate or Clean check run its expected 3–7 min; never kill it early or start a second build of this repo meanwhile.

Non-negotiables:
- **Never run a separate compile step before a gate.** Every gate compiles. "Compile, then gate" is forbidden.
- **Never weaken a gate without the owner's explicit approval:** no removed tasks, suppressions, baselines, `@Ignore`,
  disabled lint IDs, `lint { ignoreTestSources = true }`, `checkReleaseBuilds = false`, or disabled `ArchitectureTest` rules.
- **Never move a check between tiers without owner approval.** `assembleDebug` stays in the commit gate, `assembleRelease` stays in the full gate.
- Keep `kotlin.compiler.execution.strategy=daemon`. On "Could not connect to Kotlin compile daemon", fix the environment; never reintroduce `in-process`.

Host rules (shared 4-core aarch64 machine):
- **Shell environment:** `org.gradle.java.home` only selects the daemon JVM. The Gradle launcher also needs a JVM, and a fresh
  clone has no `local.properties`. If `JAVA_HOME` or `ANDROID_HOME` is empty in your shell (non-interactive shells may not read
  `~/.bashrc`), first prefix commands with `export JAVA_HOME=$HOME/.jdks/jbr-21.0.11 ANDROID_HOME=$HOME/Android/Sdk &&`.
  Never edit `~/.bashrc`, `~/.gradle/`, the JDK, or the SDK.
- `~/.gradle/init.d/ramdisk.gradle.kts` moves every build dir to `/mnt/fastdisk/coder/<rootProjectName>-<hash>/` (tmpfs),
  one dir per checkout path. Look there for reports, APKs, and test XML, not in `app/build/`.
  This is why the Clean check's `./gradlew clean` is mandatory: without it the RAM disk fills up.
- Never `pkill java` or `pkill GradleWrapperMain`. Stop only daemons you started. Builds reuse idle daemons, so a daemon whose
  log mentions your directory may belong to another project. It is yours only if the **first** `currentDir=` in
  `~/.gradle/daemon/<ver>/daemon-<pid>.out.log` is your checkout. If in doubt, leave it to idle out.
- When timing builds, make every edit unique (random token) and treat `FROM-CACHE` runs as non-measurements.
- **Devices (manual device checks):**
  - Use only `127.0.0.1:5557` (Android 10, API 29) and `127.0.0.1:5556` (Android 11, API 30). Always pass `adb -s <serial>`.
  - Android 17 is available at `atlas-1:5517` on request. If it isn't connected, ask the owner to make it available before using it.
  - **Never use `emulator-5554` or `127.0.0.1:5555`.**
  - Neither emulator has TalkBack installed (checked 2026-12-10).
- **Git:** commit on the current branch. Ask before `git push`, `--amend`, `--force`, rebases, or branch deletion.
  Never commit `local.properties`, keystores, or `.env`.

## 3. Architecture & Dependency Rules

- `RedirectApplication` owns the one process-lifetime `AppContainer`: one `OkHttpClient` (redirects off), `RedirectApiClient`,
  `KeystoreCredentialStore`, `RedirectRepository`, `ContentResolverDocumentStore`, and `viewModelFactory { initializer { … } }`.
  Test seam (blueprint §1 decision 2): `AppContainer`'s nullable `credentialStore`/`documentStore`/`httpInterceptor` overrides
  and `open fun createContainer()`. Activity-level tests use it; never construct fakes or real stores outside it.
- `AppViewModel` (Activity scope) owns a session `ViewModelStore` keyed by `SessionState.epoch`. `epoch` increments when the
  session becomes authenticated **and** when it ends (`signOut()`/`endSession()`, D22). On an epoch change or `onCleared()` the
  old store is `clear()`ed, so links, stats, tokens, and running jobs never outlive the session. Never defer it to the next sign-in.
  The only exception is the repository-held `PendingImport` (§4 Import, D23). Never keep session data in a ViewModel past `epoch`.
  `RedirectApp` provides the store as `LocalViewModelStoreOwner` around `AuthScreen` and the authenticated `NavHost`.
  `rememberNavController()` stays inside the authenticated branch. `LinkStatsViewModel` takes a plain `linkId: String`.
- The `@Serializable` models in `domain/model/` are shared by `data` and `ui`: no DTO/domain/UI mappers.
  Exceptions live in `domain/model/ApiErrors.kt`.
- `RedirectRepository` owns export pagination and chunked import, wrapping **each chunk** in `runAuthenticated`.
  `RedirectApiClient` is transport only: one function per endpoint, no page or chunk loops, private cancellable
  `enqueue()` helper (`call.cancel()` on cancellation, 16 MB response cap; D24).
  No `TransferCoordinator`.
- Add an abstraction only if it has a second implementation (a test fake) or enforces a rule here.

### Dependency rules (verbatim from blueprint §2.2)

"Depend on" means an `import` **or** a fully-qualified reference. `P` = `me.azraftaohid.redirect`.

| ID | Package | MAY depend on | MUST NOT depend on |
| :--- | :--- | :--- | :--- |
| R1 | `P` (root files) | anything | — (only `AppContainer` constructs `data/` and `platform/` implementations) |
| R2 | `P.domain.**` | Kotlin stdlib, `kotlinx.serialization.*`, `kotlinx.coroutines.*`, `java.*`, `P.domain.**` | `android.*`, `androidx.*`, `okhttp3.*`, `okio.*`, `com.google.zxing.*`, `P.data.**`, `P.platform.**`, `P.ui.**` |
| R3 | `P.data.network` | `okhttp3.*`, `kotlinx.*`, `java.*`, `P.domain.**` | `android.*`, `androidx.*`, `P.data.storage`, `P.data.repository`, `P.platform.**`, `P.ui.**` |
| R4 | `P.data.storage` | `android.*`, `kotlinx.*`, `java.*`, `P.domain.**` | `okhttp3.*`, `P.data.network`, `P.data.repository`, `P.platform.**`, `P.ui.**` |
| R5 | `P.data.repository` | `P.data.network`, `P.data.storage`, `P.domain.**`, `kotlinx.*`, `java.*` | `android.*`, `androidx.*`, `okhttp3.*`, `P.platform.**`, `P.ui.**` |
| R6 | `P.platform.**` | `android.*`, `androidx.core.*`, `com.google.zxing.*`, `java.*`, `kotlinx.*`, `P.domain.**` | `P.data.**`, `P.ui.**` |
| R7 | `P.ui.**/*ViewModel.kt` | `androidx.lifecycle.*`, `kotlinx.*`, `P.data.repository`, `P.domain.**`, `P.platform.DocumentStore` | `android.*`, `androidx.compose.*`, `okhttp3.*`, `P.data.network`, `P.data.storage`, other `P.platform.*` |
| R8 | `P.ui.**` (all other files) | `androidx.*`, `android.*`, `P.ui.**`, `P.domain.**`, `P.platform.**` | `P.data.**`, `okhttp3.*` |

Behavioral rules (same file):
- **R9:** In `P.ui.**` and `P.data.repository`, do not write `catch (x: Exception)`, `catch (x: Throwable)`, or `runCatching {`. Catch specific types, or use `runSuspendCatching { }` from `P.domain.util`, which always rethrows `CancellationException`.
- **R10:** `src/main` contains no `android.util.Log`, `println(`, `printStackTrace(`, or `HttpLoggingInterceptor`.
- **R11:** Composables never launch network or file I/O. Long work runs in `viewModelScope` (export and import survive tab switches and rotation).
- **R12:** Only `RedirectRepository` decides sign-out. Only a `401` outside the KV grace window ends a session automatically.

How the rules are enforced:
- `app/src/test/java/me/azraftaohid/redirect/ArchitectureTest.kt` mechanically enforces **R2–R10 only**. R1, R11, and R12 are review rules.
- The **MUST NOT** column is a denylist. The MAY column is descriptive, not an allowlist. For example, `javax.crypto.*` in
  `data/storage` and `java.io.*`/`P.ui.**` in ViewModels are fine. Never implement MAY as an allowlist.
- R9 applies to any variable name (`e`, `_`, …).
- `ArchitectureTest` keeps an explicit `enabledRules` set. Enable a rule in the step that satisfies it, and never remove one.
  All of R2–R10 must be enabled by the end of Step 7.

## 4. Security & Product Invariants (owner decisions, binding)

- `minSdk = 28`, `targetSdk = 36`, compileSdk 37.1, Java 11. Robolectric tests use `@Config(sdk = [36])`.
- **Credentials:** use the `CredentialStore` interface. `KeystoreCredentialStore` uses AES-256-GCM in `AndroidKeyStore`
  (alias `redirect_credentials_v1`) and stores one encrypted `ServerConfig` blob in private prefs `credentials`. It is fail-closed:
  an unreadable blob or key → delete both and return `wasReset = true`; a save failure → throw; **no plaintext fallback anywhere**.
  Call it only from the repository, on `Dispatchers.IO`. No `security-crypto` or Tink after Step 5. Tests use `FakeCredentialStore`.
- **Cleartext:** `http://` is allowed for **any** host in release (`android:usesCleartextTraffic="true"`): no host or
  private-address check, never a `network_security_config.xml`. `AuthScreen` warns persistently on `http://`;
  the warning is hidden after sign-in (`SettingsScreen` does not show it).
- **Redirects:** keep `followRedirects(false)` and `followSslRedirects(false)`.
  - A 3xx to the same host on `https://` → `RedirectApiException(code = "https_redirect")`. Any other 3xx → `AccessSessionExpiredException`.
  - A `<500` HTML response with no redirect → the "Server returned HTML instead of JSON" diagnosis.
  - Error banners show `error.message` only, never Zod `details`.
- **Tokens in UI:** copy them only via `platform/SensitiveClipboard.kt` `sensitiveClipData()` through `LocalClipboard`. Never use `LocalClipboardManager`.
- **Session clearing (D5/D11/D22/D23):** `ServerConfig` field names stay as in `Models.kt`. Both paths below run in one
  `withContext(NonCancellable + Dispatchers.IO)`: clear the credentials, then replace `SessionState` with a fresh one built from
  the cleared config (never `copy()` it) carrying `epoch = old + 1` (never the default `0`). The `epoch` change cancels the caller.
  - `signOut()` (Sign Out button, or revoking the token in use) clears `apiToken`, `tokenSetAtMillis`, `cfAccessClientId`, and `cfAccessClientSecret`, and keeps `baseUrl`.
  - `endSession(reason)` (a `401` outside the KV grace window) clears only `apiToken` and `tokenSetAtMillis`; it keeps any `PendingImport`, `signOut()` drops it.
- **Bootstrap:** `ensureBootstrapped()` runs once per process. The KV grace window is bounded to `0 until 60_000L` ms
  (D27; a negative delta from a backwards clock jump is outside the window). The outcomes:
  - 200, a 3xx/Access redirect, or a `401` inside the grace window → authenticated (with `accessExpired` or the KV warning as applicable);
  - a `401` outside the grace window → `endSession()`, which is the only outcome that clears anything;
  - every other outcome (for example 429, 5xx, `https_redirect`, or an `IOException`) keeps the session and credentials,
    with `principal = null` and `connectivityError` set.
- **Import:** 10 MB cap checked before reading and 10,000-row hard cap after parsing (D9, D26); parse on `Dispatchers.Default`. Before upload, assign 8-char client slugs
  (`generateValidRandomSlug(length = 8)`, unique within the file) to slugless rows. Retries reuse `uploadItems` and never
  regenerate slugs. Chunks of 200, each in `runAuthenticated`; an interruption throws `ImportInterruptedException` with
  `uncertainChunk`. `YYYY/MM/DD` is always year/month/day; `nn/nn/YYYY` uses the `SlashDateOrder` toggle.
- **Resume (D23, blueprint §6.2 step 6):** only a 401 that ends the session mid-import makes `RedirectRepository` keep an
  in-memory `PendingImport` (no credentials; never persisted), written via `beforeSessionEnd` before `epoch` changes. Cancel, `IOException`, and 5xx use the `uploadItems` retry path.
  After sign-in to the same `baseUrl`, Settings offers Resume/Discard; **never auto-resume**. Resuming re-sends from
  `uncertainChunk.first` with the same slugs. A different `baseUrl`, a discard, `signOut()`, or completion drops the record.
- **Export:** pre-check total via `limit=1`, then cursor pagination at 1,000 links/page with a 100-page cap (D25).
  Fail with "Export exceeds 100,000 links" and stop on a repeated cursor. Stream JSON via a staged writer and delete
  the created document on failure or cancellation; never write a truncated file.
- **Off the main thread:** `CredentialStore`, `DocumentStore` I/O, every CSV/JSON parse and transform, `buildExportJson`.
  I/O helpers return `Result` and catch `IOException`/`SecurityException` only.
- **Share and links:** `ACTION_SEND` stays on `MainActivity`. Handle it in `onCreate` only when `savedInstanceState == null` and
  the activity was not launched from history. No `ACTION_VIEW`, App Links, or deep links.
- **Manifest:** `allowBackup="false"`. Backup and device-transfer rules exclude `sharedpref`.
- **R8:** minify and shrinkResources stay on. `proguard-rules.pro` holds no permanent rules
  (the only allowed rule is the temporary errorprone `-dontwarn`, until Step 5).
- **Accessibility (blueprint §5.7):**
  - a switch and its label form one `toggleable(role = Role.Switch)` row with `Switch(onCheckedChange = null)`;
  - expandable rows get `role = Role.Button` plus a `stateDescription`; a `Canvas` chart gets a summary `contentDescription`;
  - text-bearing controls use `heightIn(min = 48.dp)`, never `height(48.dp)`; toggle labels name the action ("Show token"/"Hide token");
  - clickable chips get a `role` and an `onClickLabel`;
  - every screen's Robolectric test calls `assertActionableNodesLabeled()`; never rely on `enableAccessibilityChecks()` (a no-op under Robolectric).
- New UI text may be string literals. Never leave an unused resource behind (`UnusedResources` is an error).

## 5. Legacy Code Rule & Hard Boundaries

- Today's code is **transitional**: `com.example`, `SecurePreferences`, repositories built in `MainActivity`, composables calling
  the repository, generic catches, and transfer loops in `RedirectApiClient`. Never copy its patterns into new or touched code.
  Write every touched line to the target rules above.
- Stay inside the active MIGRATION step. Do not refactor files the step does not list, even when you see violations. Note them instead.
- Changes that `docs/TARGET_BLUEPRINT.md` specifies for the active step are already approved. Do them without asking.
  Examples: the Step 1 SDK, toolchain, signing, and `gradle.properties` changes, and the Step 2 Spotless plugin.

**Ask the owner first, and wait for an explicit yes, before any change that departs from the blueprint or the active step.** In particular:
- anything in `~/project/redirect`;
- SDK levels other than `28`/`36`/`37.1`;
- a manifest permission or intent filter, or a dependency or plugin the blueprint does not list
  (especially anything on the §1 excluded list);
- signing, wrapper, or `gradle.properties` changes beyond blueprint §3.3;
- gate changes (see the non-negotiables in §2 above);
- the session/auth or credential contract (§4 above: clearing, bootstrap outcomes, `epoch`, the KV grace window, fail-closed storage);
- the cleartext, redirect, or deep-link rules (§4 above);
- reordering, merging, or skipping MIGRATION steps.
