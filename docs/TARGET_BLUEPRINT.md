# Target Architecture & Engineering Blueprint: Redirect for Android

> **Scope:** Target architecture and engineering standards for `~/project/redirect-android` only, derived from the verified findings and owner decisions in [AUDIT_REPORT.md](AUDIT_REPORT.md) (§3 findings, §4 decisions, §5 verification log). The backend (`~/project/redirect`) is a fixed, read-only contract.
> **Design principle:** Proportional engineering. Redirect is a ~12K LOC single-module REST client for a self-hosted URL shortener: no multi-module split, no DI framework, no local database, no speculative abstraction layers. An abstraction exists here only if it has a second implementation (a test fake) or enforces a documented rule.
> **Revision (2026-12-17):** Applies owner decisions D24–D27 from the cost and loop audit (`COST_AND_LOOP_AUDIT.md`): cancellable `enqueue()` with a 16 MB response cap (§1 decision 7), 1,000-link export pages with pre-check/streaming/cleanup (§6.3), a 10,000-row import hard cap (§6.1), and a non-negative KV grace-window lower bound (§5.1).
> **Revision (2026-12-10):** Applies the owner's follow-up answers (D11–D19), moves the target to an upgraded toolchain, and adopts tiered build gates from `~/agent-playbooks/gradle-gate-speed.md` (§7.0, §11). Every Gradle gate in §7 was run on a scratch copy of this repo with that toolchain: Gradle 9.9.3, AGP 9.5.3, Kotlin 2.5.0, JBR 21, compileSdk 37.1, Robolectric 4.18.1, Linux aarch64. Later 2026-12-10 changes apply D22 and D23: ending a session discards the session's ViewModels at once (§1 decision 4, §5.2), and only an import interrupted by an automatic session end is kept for resumption (§6.2 step 6). The 2026-12-09 revision synced the blueprint with the corrected audit, applied the §4 decisions, and removed over-engineered items. See Appendix A.

---

## 0. Owner Decisions (binding)

| # | Decision (AUDIT_REPORT §4) | Applied in this blueprint |
| :--- | :--- | :--- |
| D1 | Not published; released independently; no backward compatibility; `applicationId = me.azraftaohid.redirect` | §3.1 identity, package root `me.azraftaohid.redirect`, all AI Studio scaffolding removed (§3.3), no credential-migration code (§4.1) |
| D2 | `minSdk = 28` | §3.1; `java.time` available natively (no desugaring); cleartext is off by default on API 28+ so it must be enabled explicitly (D3); `mipmap-anydpi-v26` → `mipmap-anydpi` (§3.2) |
| D3 | Permit `http://` server URLs in **release** builds | §3.2 `android:usesCleartextTraffic="true"`; validator keeps accepting `http://`; insecure-connection warning UI and HTTPS-redirect diagnosis (§4.2) |
| D4 | Single server now; multi-server possible later | One `ServerConfig`, stored as one serialized blob (§4.1) so a profile list is an additive change later. No profile abstraction now |
| D5 | Sign Out clears `CF-Access-Client-Id`/`Secret` too | §5.2 `signOut()` contract |
| D6 | Online-only | No Room/DataStore/cache. All reads hit the Worker |
| D7 | Share stays in the full app for v1 (bottom-sheet later); no deep links in v1 | `ACTION_SEND` stays on `MainActivity` (§5.4). No `ACTION_VIEW`/App Links. `ShareParser` and `ShareViewModel` stay free of navigation types so a future share sheet can reuse them |
| D8 | English-only | No string-migration work. Existing `strings.xml` entries stay; new UI text may be literals. Unused resources are deleted (§3.2) |
| D9 | Imports of 1,000–5,000 rows | 10 MB file cap, whole-file parsing on `Dispatchers.Default`, no streaming parser (§6) |
| D10 | Import retries must be idempotent | Client-assigned slugs before upload (§6.2) |
| D11 | A `401` that ends the session keeps the Zero Trust headers | §5.2 `endSession()` contract (confirmed) |
| D12 | `http://` is allowed for **any** host, not only private/LAN addresses | §4.2: no host restriction, no `network_security_config.xml`; warning UI only |
| D13 | No CI yet; target Robolectric 4.18.1 (Linux ARM64 support) | §7.0: local gate tiers; §7.3: no host requirement |
| D14 | One-time formatter reformat approved | §7.1 adoption commit |
| D15 | Upgrade toolchain/dependencies at the maintainer's discretion | §3.1 version table (all verified), §3.4 R8 rules dropped, §10 step 1; wrapper → Gradle 9.9.3 so `org.gradle.tooling.parallel=true` in `gradle.properties` takes effect (the property exists from Gradle 9.4) |
| D16 | Slash dates: prefer year/month/day; otherwise add a toggle | §6.1: `YYYY/MM/DD` is always read as year/month/day; `nn/nn/YYYY` gets a Month-first / Day-first toggle, preselected by detection |
| D17 | Include necessary accessibility work | §5.7 fixes + §8 label check |
| D18 | `targetSdk` stays 36 for now | §3.1 |
| D19 | Upgrade early (preferred) | §10 step 1 is the toolchain upgrade, before formatting and refactors |
| D20 | Install SDK platform `android-37.1` | Done 2026-12-10 (§3.1) |
| D21 | Keep the lint speed-ups off (`ignoreTestSources`, `checkReleaseBuilds = false`) | §7.0 "Not adopted"; §7.2 block unchanged |
| D22 | After sign-out (or any session end), the previous session's tokens and loaded data must not stay in memory | §1 decision 4: `epoch` also increments when a session ends, clearing the session `ViewModelStore` immediately; §5.2: `SessionState` is replaced, not copied. The one exception is D23 |
| D23 | An explicit sign-out discards everything, including an interrupted import. An automatic session end (`401` outside the grace window) keeps only the interrupted import, which resumes after sign-in to the **same server**, once the user confirms. Kept in memory only: lost on process death (accepted, D6) | §5.2; §6.2 step 6 (`PendingImport` held by `RedirectRepository`) |
| D24 | Replace blocking OkHttp `execute()` with a cancellable `enqueue()` helper and cap response bodies | §1 decision 7: private `suspendCancellableCoroutine` + `enqueue()` helper inside `RedirectApiClient` calling `call.cancel()` on cancellation, plus a 16 MB response-body cap |
| D25 | Raise export page size to `1,000` (`EXPORT_MAX_LIMIT`) with a 100-page cap (same 100,000-link ceiling), pre-check total, stream JSON, and clean up failed exports | §6.3: `limit=1` pre-check, 100 pages × 1,000 links, repeated-cursor stop, staged streaming writer, delete SAF document on failure/cancellation |
| D26 | Cap imports at `10,000` rows (50 chunks of 200) | §6.1: hard row cap `MAX_IMPORT_ROWS = 10_000` enforced after parsing/array selection (2× headroom over D9 while staying within D1 free-tier daily writes and the 120 req/60 s API rate limit) |
| D27 | Require non-negative elapsed time for the KV propagation grace window | §5.1 / §5.2: `elapsed in 0 until 60_000L` so backwards clock jumps cannot keep the grace window open indefinitely |

---

## 1. Architecture

### Shape: single `:app` module + one manual `AppContainer` + UDF MVVM

```text
RedirectApplication ── owns ──► AppContainer (process lifetime, created in onCreate)
                                  ├── OkHttpClient            (single instance; redirects off)
                                  ├── RedirectApiClient        (HTTP transport only)
                                  ├── KeystoreCredentialStore  (implements CredentialStore)
                                  ├── RedirectRepository       (session, auth rules, link/token/transfer ops)
                                  ├── ContentResolverDocumentStore (implements DocumentStore)
                                  └── viewModelFactory         (lifecycle `viewModelFactory { initializer { … } }`)

MainActivity (edge-to-edge host; forwards ACTION_SEND once; passes factory into RedirectApp)
   └── RedirectApp (ui root)
         ├── AppViewModel  [Activity scope]  session state, bootstrap-once, banners, session ViewModelStore
         ├── AuthScreen        ◄ AuthViewModel        [session scope]
         └── (authenticated) NavHost inside session ViewModelStoreOwner
               ├── DashboardScreen ◄ DashboardViewModel [session scope]
               ├── ShareScreen     ◄ ShareViewModel     [session scope]
               ├── SettingsScreen  ◄ SettingsViewModel  [session scope]
               │     └── ImportLinksDialog ◄ ImportViewModel [session scope]
               └── LinkStatsScreen ◄ LinkStatsViewModel [nav-entry scope, inside session store]
```

### Decisions
1. **Single module.** Package boundaries are enforced by a JVM test (§2.3), not Gradle modules.
2. **Manual DI in `AppContainer`.** About 6 singletons and 7 ViewModels. Hilt/Koin/KSP are not used, and the `ksp` plugin is removed. This also fixes the Critical split-brain (`MainActivity.kt:27-30`): one repository and one `OkHttpClient` per process. **Test seam:** `AppContainer(context, credentialStore = null, documentStore = null, httpInterceptor = null)` builds the production implementation for any override left `null`, so construction stays inside `AppContainer` (R1). `RedirectApplication` creates it through `open fun createContainer()`. Robolectric `ActivityScenario` tests use `@Config(application = …)` with a test subclass that passes `FakeCredentialStore` and a fake OkHttp application interceptor (§8). `KeystoreCredentialStore` touches `AndroidKeyStore` only inside `load`/`save`/`clear`, never in its constructor.
3. **ViewModel creation.** `AppContainer.viewModelFactory` uses `androidx.lifecycle.viewmodel.viewModelFactory { initializer { … } }` (lifecycle 2.11.1). `LinkStatsViewModel` gets `linkId: String` from `createSavedStateHandle().toRoute<StatsRoute>().linkId` inside its initializer. The ViewModel itself takes a plain `String`, so it stays JVM-testable.
4. **Session-scoped ViewModels.** `AppViewModel` (Activity-scoped) holds a `ViewModelStore` keyed by `SessionState.epoch`. `epoch` increments on every session transition: when the session becomes authenticated **and** when it ends (`signOut()` or `endSession()`, §5.2; D22). When the epoch changes, or `AppViewModel.onCleared()` runs, the old store is `clear()`ed. The previous session's ViewModels, with their links, stats, token lists, revealed tokens, and running jobs (including an in-progress import or export), are therefore discarded the moment the session ends, not at the next sign-in. The only state that outlives an automatic session end is an interrupted import, and `RedirectRepository` holds it, not a ViewModel (§6.2 step 6; D23). `RedirectApp` provides the current store as `LocalViewModelStoreOwner` around `AuthScreen` and the authenticated `NavHost`, so the signed-out period gets its own store (used by `AuthViewModel`), which is cleared when sign-in succeeds. Tab ViewModels are requested with that owner. `LinkStatsViewModel` uses its nav entry, whose store also lives inside the session store. `rememberNavController()` is called inside the authenticated branch, so the back stack and its route arguments leave memory with it. Result: the ViewModels survive rotation, and sign-out and sign-in both start clean. This fixes the stale-data finding, including the token list that never loads.
5. **Models stay as they are.** The `@Serializable` data classes in `domain/model/` are shared by `data` and `ui`; there is no DTO/domain/UI mapping layer. Exception types move to `domain/model/ApiErrors.kt` (they are plain Kotlin), so ViewModels can handle them without importing `data/network/`.
6. **Transfer orchestration lives in `RedirectRepository`.** Export pagination and chunked import move out of `RedirectApiClient` into the repository, which wraps **each chunk** in `runAuthenticated`. There is no separate `TransferCoordinator` class.
7. **Private cancellable `enqueue()` helper inside `RedirectApiClient` (D24).** Replaces blocking `execute()` with a private ~15–20-line `suspendCancellableCoroutine` + `call.enqueue()` helper inside `RedirectApiClient` (not a new file) that invokes `call.cancel()` on coroutine cancellation and closes racing responses, alongside a 16 MB response-body cap.

### Deliberately excluded
Hilt/Koin/KSP · Gradle modules · Room/DataStore/offline cache · Tink · Detekt · Konsist/ArchUnit · MockWebServer · `network_security_config.xml` · DTO↔domain mappers · `ACTION_VIEW`/App Links · a localization pass · streaming import parsers.

---

## 2. Package Boundaries

### 2.1 Layout (`app/src/main/java/me/azraftaohid/redirect/`)

```text
me/azraftaohid/redirect/
├── RedirectApplication.kt        # creates AppContainer
├── AppContainer.kt               # singletons + viewModelFactory (only place that constructs data/ & platform/ impls)
├── MainActivity.kt               # edge-to-edge, ACTION_SEND handling, setContent { RedirectApp(factory) }
├── domain/
│   ├── model/                    # Models.kt (unchanged), SessionState.kt (moved from data/repository), ApiErrors.kt, PendingImport.kt
│   ├── importer/                 # DynamicImporter.kt, CsvAndTimestampParser.kt (moved from domain/util)
│   └── util/                     # ValidationUtils, ShareParser, StatsUtils, DateUtils, TransferUtils, Coroutines.kt (runSuspendCatching)
├── data/
│   ├── network/RedirectApiClient.kt     # one function per endpoint; executeJson; no loops over pages/chunks
│   ├── storage/CredentialStore.kt       # interface + KeystoreCredentialStore
│   └── repository/RedirectRepository.kt # session, bootstrap, runAuthenticated, links/tokens/stats, export & chunked import
├── platform/
│   ├── DocumentStore.kt          # interface + ContentResolverDocumentStore (display name, capped read, write)
│   ├── QrCodes.kt                # ZXing bitmap + FileProvider cache write (moved from domain/util/QrUtils.kt)
│   └── SensitiveClipboard.kt     # sensitiveClipData(): ClipData with EXTRA_IS_SENSITIVE (§4.3)
└── ui/
    ├── RedirectApp.kt            # routes (@Serializable), auth gate, session owner, NavHost, bar/rail
    ├── AppViewModel.kt
    ├── theme/                    # unchanged
    ├── components/               # existing components + FocusBringIntoView.kt (shared keyboard helper)
    └── screens/
        ├── auth/                 # AuthScreen.kt, AuthViewModel.kt
        ├── dashboard/            # DashboardScreen.kt, DashboardViewModel.kt
        ├── share/                # ShareScreen.kt, ShareViewModel.kt
        ├── stats/                # LinkStatsScreen.kt, LinkStatsViewModel.kt
        └── settings/             # SettingsScreen.kt, SettingsViewModel.kt, ImportLinksDialog.kt,
                                  # ImportMappingSection.kt, ImportResultsSection.kt, ImportViewModel.kt
```

Splitting files further (`DynamicImporter.kt` 838 LOC, `SettingsScreen.kt` 929 LOC) is allowed but not required.

### 2.2 Dependency rules (copy verbatim into `AGENTS.md`)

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

### 2.3 Enforcement: `app/src/test/java/me/azraftaohid/redirect/ArchitectureTest.kt`
A pure-JVM test, run by `:app:testDebugUnitTest`, that reads `src/main/java/me/azraftaohid/redirect/**.kt` (the working directory is `app/`). For each rule R2–R8 it fails on any non-comment line that contains a banned `import <prefix>` or a banned `P.<pkg>.` qualified reference. R9 and R10 are substring checks. Each failure message lists `file:line: text`. No new dependency is needed.

*Verified:* a prototype of this test ran on the current code (under `com.example`) and flagged exactly the audit's violations: `QrUtils` importing `android.*` in `domain/`, `AuthScreen`/`SettingsScreen` importing `data.repository`, and 24 generic catches in `ui/` + `data/repository/`. The logging rule passed.

---

## 3. Build & Platform Setup

### 3.1 Identity & SDK (`app/build.gradle.kts`)
- `namespace = "me.azraftaohid.redirect"`, `applicationId = "me.azraftaohid.redirect"`. Move every source set (`main`, `test`, `androidTest`) from `com/example` to `me/azraftaohid/redirect`. The FileProvider authority is already `${applicationId}.fileprovider`, and `QrUtils` uses `context.packageName`, so both follow automatically.
- `minSdk = 28`, `compileSdk { version = release(37) { minorApiLevel = 1 } }`, Java 11 (unchanged).
- **SDK prerequisite:** `platforms;android-37.1` (revision 1). It was installed into `~/Android/Sdk` on 2026-12-10 with the owner's approval (D20), copied from the package AGP downloaded during verification. The existing build-tools 36.0.0 is enough for AGP 9.5.3. On another machine, install it with `sdkmanager "platforms;android-37.1"`.
- **`targetSdk = 36` (unchanged, D18).** Raising it to 37 opts into Android 17 behavior changes that cannot be verified without an Android 17 device. Revisit later as a separate one-line change, after a release smoke test (§8) on an Android 17 device. Robolectric tests stay on `@Config(sdk = [36])` to match.
- **Toolchain and dependencies (D15).** Each version is the latest stable release as of 2026-12-10, and the whole set passed every §7 gate together (Appendix A):

  | Item | Current → Target | Note |
  | :--- | :--- | :--- |
  | Gradle wrapper | 9.3.1 → **9.9.3** | Add `distributionSha256Sum=4f2135b741f272acc88c168a52202a0a63fceee0cd61ee753da79694cd2b1e4b`. Keep `org.gradle.tooling.parallel=true` |
  | AGP | 9.1.1 → **9.5.3** | Built-in Kotlin stays (no `kotlin-android` plugin) |
  | Kotlin (serialization + Compose compiler plugins) | 2.2.10 → **2.5.0** | |
  | Compose BOM | 2024.09.00 → **2026.12.00** | Compose 1.13.1; this BOM is what requires compileSdk 37.1 |
  | navigation-compose | 2.8.9 → **2.10.2** | Requires compileSdk 37 |
  | lifecycle (runtime, viewmodel-compose, runtime-compose) | 2.8.7 → **2.11.1** | |
  | activity-compose / core-ktx | → **1.13.0 / 1.19.1** | |
  | kotlinx-coroutines / kotlinx-serialization-json | → **1.11.0 / 1.13.0** | |
  | OkHttp | 4.10.0 → **5.5.1** | No R8 rules needed any more (§3.4). Remove `logging-interceptor` (R10) |
  | ZXing core | → **3.5.4** | |
  | Robolectric | 4.16.1 → **4.18.1** | Runs on Linux aarch64 (D13) |
  | junit / androidx.test ext-junit / espresso | → **4.13.2 / 1.3.0 / 3.7.0** | |

  Code changes that the upgrade **requires** (part of the same commit):
  - Lint 9.5.3 adds two errors (`LocalContextGetResourceValueCall`):
    - `AuthScreen.kt:485`: in step 1, read the string with `stringResource` before launching, or use `LocalResources.current`. The ping logic moves into `AuthViewModel` later (step 6, §9).
    - `QrCodeModal.kt:82`: read the strings with `stringResource` before launching, or use `LocalResources.current`.

  Deprecations to migrate in the same release. These are compiler warnings only and fail no gate:
  - `LocalClipboardManager` → `LocalClipboard` (6 screens; §4.3).
  - `PasswordVisualTransformation` → `OutlinedSecureTextField` (`AuthScreen.kt:250,347`, `SettingsScreen.kt:813`).
  - `Icons.Filled.Sort`/`Logout` → `Icons.AutoMirrored.Filled.*`.
  - In tests, `createComposeRule` → `androidx.compose.ui.test.junit4.v2.createComposeRule`.

### 3.2 Manifest & resources
- `<application android:allowBackup="false" android:usesCleartextTraffic="true" …>`. D3/D12 require this: from API 28, cleartext is blocked unless enabled. It applies to every host (D12), so no `network_security_config.xml` is needed. Lint raises no warning for this attribute (verified).
- `res/xml/data_extraction_rules.xml`: `<cloud-backup><exclude domain="sharedpref" path="."/></cloud-backup>` **and** `<device-transfer><exclude domain="sharedpref" path="."/></device-transfer>`. `res/xml/backup_rules.xml`: the same `<exclude domain="sharedpref" path="."/>`.
- Rename `res/mipmap-anydpi-v26/` → `res/mipmap-anydpi/` (lint `ObsoleteSdkInt` fires at `minSdk 28`; verified).
- Delete the 14 unused resources: `res/values/colors.xml` (all 7 template colors) and the strings `form_no_changes`, `links_copied_toast`, `auth_kv_grace_warning`, `import_summary_{created,updated,skipped,failed}` (verified by lint).
- No `ACTION_VIEW` intent filters (D7).

### 3.3 Remove AI Studio scaffolding and unused build surface (D1)
- `app/build.gradle.kts`: delete the AI Studio comments, the `debugConfig` signing config (debug uses the default debug keystore; **this also fixes a current break**: `debugConfig` points at `${rootDir}/debug.keystore`, which is gitignored, so `:app:assembleDebug` fails on every fresh checkout, verified), the `secrets { }` and `googleServices { }` blocks, the `import com.google.gms…` line, the `ksp`/`secrets`/`google-services` plugins, `implementation(libs.logging.interceptor)`, `implementation(libs.androidx.security.crypto)`, and every commented-out dependency line.
- Root `build.gradle.kts`: delete the `ksp`/`secrets`/`google-services` plugin aliases. `gradle/libs.versions.toml`: delete their versions, plugin aliases, and every library entry that no longer has a consumer (firebase, camera, room, retrofit, moshi, coil, accompanist, play-services-location, datastore, credentials, googleid, logging-interceptor, security-crypto).
- `gradle.properties`:
  - Delete `googleServices.missing.passthrough=true`.
  - Replace `kotlin.compiler.execution.strategy=in-process` and its "Could not connect to Kotlin compile daemon" comment with `kotlin.compiler.execution.strategy=daemon`. Write the default explicitly so nobody re-adds the template workaround.
    - The daemon starts and connects on this host (verified).
    - On Kotlin 2.5.0 both strategies compile incrementally, and the daemon is modestly faster: 2.6–2.9s against 3.3–4.5s for a warm one-file ABI change, and 2.9s against 8.8s for `compileDebugKotlin` inside the commit gate.
    - On the current Kotlin 2.2.10, the playbook found `in-process` to be non-incremental.
    - The cost is one extra JVM (it inherits `-Xmx4g`).
  - Keep `org.gradle.caching`, `org.gradle.configuration-cache`, `org.gradle.parallel`, `org.gradle.tooling.parallel`, and `org.gradle.workers.max=4`.
- Delete `metadata.json`, `.env.example`, `public/assets/aistudio/repomix-output_7e566c0a.xml`.
- Release signing: a `release` signing config that reads `KEYSTORE_PATH`, `STORE_PASSWORD`, `KEY_ALIAS`, and `KEY_PASSWORD` from the environment, assigned to `buildTypes.release` **only when `KEYSTORE_PATH` is set**. The gates (§7) therefore never need a keystore: `:app:assembleRelease` then produces `app-release-unsigned.apk` (verified). The current config always assigns a signing config with a fallback path, so `assembleRelease` fails without a keystore.
- **Add the Gradle wrapper.** No `gradle` is on `PATH`. Run the cached distribution instead: `~/.gradle/wrapper/dists/gradle-9.3.1-bin/*/gradle-9.3.1/bin/gradle`. The repo contains only `gradle/wrapper/gradle-wrapper.properties`. `gradlew`, `gradlew.bat`, and `gradle/wrapper/gradle-wrapper.jar` are missing, so no `./gradlew` command works today. Generate them with `gradle wrapper --gradle-version 9.9.3 --gradle-distribution-sha256-sum 4f2135b741f272acc88c168a52202a0a63fceee0cd61ee753da79694cd2b1e4b` and commit them. (`gradle-wrapper.properties` was already moved to 9.9.3 in the repo; this step adds the scripts and jar.)

### 3.4 R8 (release)
- `isMinifyEnabled = true`, `isShrinkResources = true`, keep `proguard-android-optimize.txt`.
- `app/proguard-rules.pro` needs **no permanent rules** on the target toolchain. OkHttp 5.5.1 ships consumer rules for its optional TLS providers. R8 passed with the three OkHttp rules removed (verified; the only rule left was the temporary Tink one below).
  - The other missing-class error (`com.google.errorprone.annotations.*`, from Tink via `security-crypto`) needs a temporary `-dontwarn com.google.errorprone.annotations.**` from step 1 until `security-crypto` is removed in step 5 (§10). This is exactly the configuration verified in Appendix A.
  - Only if OkHttp stays on 4.10.0 does the release build fail with "Missing classes detected while running R8". It then needs `-dontwarn org.bouncycastle.jsse.**`, `-dontwarn org.conscrypt.**`, and `-dontwarn org.openjsse.**` (verified).
- No custom keep rules are needed for kotlinx.serialization or the `@Serializable` nav routes. R8 kept the generated `$$serializer` classes, and Navigation matches routes by `serialName`, a string constant. Runtime behavior must still be smoke-tested on a device (§8).

---

## 4. Security Baseline

### 4.1 Credential storage: fail-closed, no new dependencies
- `interface CredentialStore { fun load(): StoredCredentials; fun save(config: ServerConfig); fun clear(keepBaseUrl: Boolean) }`, where `data class StoredCredentials(val config: ServerConfig, val wasReset: Boolean)`.
- `KeystoreCredentialStore(context)`: an AES-256-GCM key in `AndroidKeyStore` (alias `redirect_credentials_v1`, not bound to user authentication). It stores `Base64(iv ‖ ciphertext)` of `Json.encodeToString(ServerConfig)` under one key in a plain private `SharedPreferences` file (`credentials`).
  - Decryption or parse failure (`GeneralSecurityException`, `IllegalArgumentException`, `SerializationException`, missing key after a device transfer) → delete the entry **and** the key, then return `wasReset = true`. The repository shows "Stored credentials could not be read. Sign in again."
  - Keystore failure on `save` → throw. `connect()` reports "This device can't store credentials securely." There is **no plaintext fallback path anywhere**.
  - Called only from the repository on `Dispatchers.IO` (first Keystore access can take ~100 ms).
- `androidx.security:security-crypto` is removed with no migration code (D1: no installed base; the new `applicationId` is a fresh install anyway).
- Tests use an in-memory `FakeCredentialStore` (Robolectric has no `AndroidKeyStore`). `KeystoreCredentialStore` gets one instrumented test (round-trip + corrupt-blob reset) in `androidTest`.
- Why not Tink + DataStore: two new dependencies (and Tink's R8 noise) to protect five strings. The Keystore API covers everything needed at `minSdk 28`.

### 4.2 Transport
- Keep `followRedirects(false)` and `followSslRedirects(false)`.
- `http://` stays accepted for any host (D3, D12). The validator gets no private-address check. `AuthScreen` and `SettingsScreen` show a persistent warning when the stored base URL uses `http://`: "Unencrypted connection: your API token and Zero Trust secret are sent in plain text."
- Redirect diagnosis (made likelier by D3). On a 3xx, if `Location` points to the same host with `https://`, throw `RedirectApiException(code = "https_redirect")` with the message "Server redirects to HTTPS. Use https:// in the server URL." Otherwise keep `AccessSessionExpiredException`. For a `<500` HTML response with **no** redirect, report "Server returned HTML instead of JSON. Check the server URL or Cloudflare Access headers." The Worker answers all `/api/*` paths with JSON (`redirect/apps/api/src/index.ts:49-50, 62-66`).
- Error banners show `error.message` only. Zod `details` are no longer stringified into the UI.
- Path IDs are added with `HttpUrl.Builder.addPathSegment()`, so each id is percent-encoded as exactly one path segment (empty, `.`, and `..` are rejected). They normally come from server responses (UUIDs / `[A-Za-z0-9]{10}` / `"initial"`; audit §5), but are never interpolated raw.

### 4.3 Secrets in UI
- `platform/SensitiveClipboard.kt` exposes `fun sensitiveClipData(label: String, text: String): ClipData`. It sets `ClipDescription.EXTRA_IS_SENSITIVE` on API 33+ and the literal extra `"android.content.extra.IS_SENSITIVE"` on API 28–32. UI code copies with `LocalClipboard.current.setClipEntry(ClipEntry(sensitiveClipData(…)))` from a `rememberCoroutineScope()`. Used for the stored-token copy and the revealed-token copy in Settings.
- Short-link copies use the same `LocalClipboard` API with a plain `ClipData` (`LocalClipboardManager` is deprecated at Compose 1.13).
- R10 bans all logging, so no HTTP logging interceptor exists in any build type.

---

## 5. Reliability & Lifecycle

### 5.1 Bootstrap (fixes the Critical split-brain and the [NEW][High] token wipe)
- `RedirectRepository.ensureBootstrapped()` runs once per process. It is guarded by a flag that is set only when verification completes, so a run cancelled by rotation restarts. `AppViewModel` calls it.
- `bootstrapVerify()` outcomes:
  - 200 → authenticated.
  - 3xx/Access → authenticated + `accessExpired`.
  - `401` inside the grace window (`0 until 60_000L` ms; D27 — a backwards clock jump is outside the window) → authenticated + KV warning.
  - `401` outside it → `endSession()`.
  - **any other status (429, 5xx, `https_redirect`) or `IOException`** → stay authenticated, set `principal = null` and `connectivityError = message`, and **never clear credentials**.
- When `principal == null`, `AppViewModel` re-runs `verifyAuth` after the next successful authenticated request. Settings also shows a "Re-verify" action. This fixes the offline-launch token-management lockout.

### 5.2 Session-ending contract (D5, D11, D22, D23)
| Trigger | Function | Clears |
| :--- | :--- | :--- |
| "Sign Out" button | `signOut()` | `apiToken`, `tokenSetAt`, `cfAccessClientId`, `cfAccessClientSecret` (keeps `baseUrl`) |
| Revoking the token currently in use (Settings) | `signOut()` | same as above |
| `401` outside the KV grace window | `endSession(reason)` | `apiToken`, `tokenSetAt` only (keeps Zero Trust headers; they did not cause the 401; D11) |

Every path runs as one `withContext(NonCancellable + Dispatchers.IO)` block, in this order:
1. Clear the credentials.
2. Replace the repository's `SessionState` with a fresh one built from the cleared stored config. Never use a `copy()` of the old state, so no token, `principal`, or warning survives in it. The new state's `epoch` is the old `epoch + 1`, never the constructor default.
3. That `epoch` change clears the session `ViewModelStore` and cancels its work (§1 decision 4; D22).

The caller usually runs in a session-scoped `viewModelScope`, which step 3 cancels. Without `NonCancellable`, a cancellation could land between steps 1 and 2 and leave cleared credentials behind an authenticated UI.

The next sign-in increments `epoch` again.

Interrupted import (D23; §6.2 step 6):
- `endSession()` keeps the repository's `PendingImport`.
- `signOut()`, for both of its triggers, discards it.
- A sign-in to a different `baseUrl` also discards it.

### 5.3 Coroutines & state
- R9 everywhere in `ui/` and `data/repository/`. In particular, the export path must not turn cancellation into `exportStatusMessage`.
- `DashboardViewModel`:
  - one `fetchJob`, cancelled before each new fetch;
  - remove the explicit `fetchLinks()` after `quickShorten`/`createFromForm`/`confirmDelete` (`linksVersion` already refreshes);
  - when a delete empties a page with `offset > 0`, step back one page;
  - clamp the search input to 200 characters (`MAX_SEARCH_LENGTH`).
- `LinkStatsViewModel`: one `loadJob`, cancelled before each load. `LinkStatsScreen` shows a linear progress indicator and an inline error banner whenever `isLoading`/`error` are set, **even when `stats != null`**. On a failed period switch, revert `selectedDays` to the period of the data on screen.
- One-shot events: `Channel<Event>(Channel.BUFFERED)` exposed as `receiveAsFlow()`, so "…AndCopied" events are not dropped while the screen isn't collecting.
- Form drafts (`AuthScreen`, `LinkFormSheet`, Zero Trust dialog, create-token dialog) live in ViewModel state or `rememberSaveable`. Secure fields migrated to `OutlinedSecureTextField` (§3.1) keep their state in `rememberTextFieldState()`, which already survives configuration changes.

### 5.4 Incoming share (D7)
- `MainActivity.onCreate` handles `intent` only when `savedInstanceState == null` **and** `FLAG_ACTIVITY_LAUNCHED_FROM_HISTORY` is not set. `onNewIntent` always handles.
- The pending `SharedPayload` (url, title) is saved in `onSaveInstanceState` until consumed, so it survives rotation on the auth screen.

### 5.5 Main thread
- Never on the main thread:
  - `CredentialStore` access;
  - file reads/writes (`DocumentStore`);
  - every CSV/JSON parse and `DynamicImporter.transformMappedRows` call, including mapping edits (`toggleCustomizeV1Mapping`, `selectJsonArrayPath`, `updateCsvOptions`, `updateFieldMode`, `updateSourceField`);
  - `TransferUtils.buildExportJson`.
- Remove the 50,000-character threshold branch: always parse on `Dispatchers.Default`, and cancel the previous transform job on each edit.
- The QR preview bitmap is generated on `Dispatchers.Default`, with a progress indicator until it is ready.

### 5.6 Crash-proof I/O
- `ContentResolverDocumentStore` returns `Result` for display-name lookup, capped read, and write. It catches `IOException` and `SecurityException`, never generic `Exception`. The QR save/share helpers in `platform/QrCodes.kt` do the same. No `ContentResolver` call happens directly in a composable.
- `startActivity(Intent.createChooser(…))` needs no guard (audit §5).

### 5.7 Accessibility (D17)
Scope: what TalkBack, Switch Access, and large font scales need to work. A full WCAG audit is out of scope. Findings come from a code read of `ui/` plus a Robolectric semantics probe:

| # | Problem (verified) | Fix |
| :--- | :--- | :--- |
| A1 | Switches have no accessible name. TalkBack announces "On, switch" with no subject. The `LinkRowCard.kt:198` switch was confirmed unlabeled by the probe, and the `LinkFormSheet.kt:362,390` switches have their label only in a sibling `Text`. `ImportLinksDialog.kt:738-768` has a clickable row **and** a separate switch, giving two focus stops for one setting | Make the label and switch one control: `Row(Modifier.toggleable(value, role = Role.Switch, onValueChange = …))` with `Switch(checked, onCheckedChange = null)`. In `LinkRowCard`, wrap only the switch and its status text ("Active/Paused/Expired"), because the row also holds a button |
| A2 | Expand/collapse rows (`ImportMappingSection.kt:122, :278`) expose no state | `Modifier.clickable(role = Role.Button, onClickLabel = …)` + `semantics { stateDescription = if (expanded) "Expanded" else "Collapsed" }` |
| A3 | `DailyChart` is a bare `Canvas`. The per-day values can only be reached by touch-and-drag, so screen-reader users get nothing | `Modifier.semantics { contentDescription = "Daily clicks <first date>–<last date>: total N, peak M on <date>" }` on the canvas. The breakdown lists below it are already text |
| A4 | 18 `Modifier.height(48.dp)` on text-bearing buttons and rows (Settings, Share, Dashboard, Import, Auth, `LinkFormSheet`) clip their labels at large font scales | `Modifier.heightIn(min = 48.dp)` |
| A5 | `SettingsScreen.kt:245` "Toggle token visibility" does not say which action happens | "Show token" / "Hide token", as `AuthScreen` already does |
| A6 | Tag chips (`LinkRowCard.kt:156`) are clickable `Surface`s with no role | `Modifier.clickable(role = Role.Button, onClickLabel = "Filter by tag") { … }` |

Not needed, verified:
- **Icon-only buttons.** All 16 `IconButton`s already have a `contentDescription`.
- **Small touch targets.** Compose extends a small clickable's touch bounds to 48dp: the probe measured a 20dp clickable at 48dp touch bounds.
- **Color-only status.** Link status is always shown as text.

---

## 6. Import / Export

### 6.1 Limits & flow (D9, D26)
- `ImportViewModel.onFilePicked(uri: String)` calls `DocumentStore.readText(uri, maxBytes = 10 * 1024 * 1024)`. It rejects larger files before reading, using `OpenableColumns.SIZE`, plus a bounded read as a backstop. Parsing runs on `Dispatchers.Default`.
- Hard row cap of `10,000` rows (`MAX_IMPORT_ROWS = 10_000`, D26), enforced after parsing or array/CSV option selection; files exceeding the cap are rejected with a clear `parseError` before transforming or uploading.
- At up to 10,000 rows, holding `rawContent`, `rawRows`, and `transformedResult` in memory is acceptable. No streaming parser.
- CSV slash dates (D16):
  - **`YYYY/MM/DD`** (the year-first branch of `SLASH_DATETIME_REGEX`, groups 1–3) is always read as year/month/day. This is already the case and needs no option. The mapping UI hint recommends this form.
  - **`nn/nn/YYYY`** is ambiguous, and year/month/day cannot settle it, so it gets a toggle: `enum class SlashDateOrder { MONTH_FIRST, DAY_FIRST }` in `ImportDialogState`, shown in the mapping UI as a two-option segmented button ("Month/Day/Year", "Day/Month/Year").
  - **Preselection** comes from the pure function `CsvAndTimestampParser.detectSlashDateOrder(values): SlashDateOrder?`. It scans the `nn/nn/YYYY` values of the mapped date columns:
    - any first part > 12 → `DAY_FIRST`;
    - any second part > 12 → `MONTH_FIRST`;
    - both → `null`, and those rows are reported as invalid dates;
    - neither → `MONTH_FIRST` (today's behavior), with the toggle shown as "not detected".
  - Changing the toggle re-runs the transform on `Dispatchers.Default` (§5.5).
  - Also apply the captured `[+-]HH:MM` offset (group 10), which is currently ignored.

### 6.2 Idempotent chunked import (D10; fixes the [NEW][High] duplicate-on-retry)
1. When the user starts an import, `ImportViewModel` assigns a slug to every valid row that has none: `ValidationUtils.generateValidRandomSlug(length = 8)`, re-drawn on collision with any slug already in the file. Eight characters (62⁸ ≈ 2.2×10¹⁴) keeps the chance of hitting an unrelated existing link negligible. That matters because under `overwrite` a collision would replace that link.
2. The slug-assigned list is stored in `ImportDialogState.uploadItems` and is the only source for both the first run and every retry. Slugs are never regenerated for a retry.
3. `RedirectRepository.importLinks(items, onConflict, onProgress)` loops in chunks of 200, calling `runAuthenticated { api.importChunk(…) }` per chunk. 401/Access/KV-grace handling therefore works mid-import (fixes the `ImportChunkException` bypass). On failure or cancellation it throws `ImportInterruptedException(partial, processedCount, uncertainChunk: IntRange)`.
4. On retry, the uncertain chunk is re-sent. With client-assigned slugs this is idempotent under both modes: `skip` returns already-created rows as `skipped`, and `overwrite` re-applies identical data. In the merged report, rows from `uncertainChunk` that come back `skipped` are shown as "already imported (interrupted attempt)" rather than counted as pre-existing.
5. The assigned slugs appear in the results table so the user can see the short links that were created.
6. **Resume after an automatic session end (D23).** If `runAuthenticated` ends the session (`401` outside the grace window) during `importLinks`, the repository stores a `PendingImport` **before `endSession()` changes `epoch`**, then throws `ImportInterruptedException`. The `epoch` change cancels the importing ViewModel's scope, so nothing after it is guaranteed to run. To make this possible, `runAuthenticated` accepts an optional non-suspending `beforeSessionEnd: () -> Unit`, which `importLinks` uses for a plain `StateFlow` write.
   - The record is in memory only and exposed as `StateFlow<PendingImport?>`. It holds `baseUrl`, the slug-assigned `items`, `onConflict`, `processedCount`, `uncertainChunk`, and the `partial` results. `PendingImport` is a plain data class in `domain/model/`.
   - Clearing the session's ViewModels (D22) does not touch it. Other interruptions (user cancel, `IOException`, a 5xx) create no record. They keep using the step 2–4 retry path from `uploadItems`.
   - After a sign-in whose `baseUrl` equals the record's, Settings shows "Resume import (N of M rows done)" with **Resume** and **Discard**. It never resumes automatically: under `overwrite`, rows may have been edited from elsewhere in the meantime.
   - `resumePendingImport(onProgress)` re-sends from `uncertainChunk.first` with the same slugs and merges the result with `partial`, using the step 4 reporting. It clears the record when it completes.
   - `discardPendingImport()`, `signOut()`, or a sign-in to a different `baseUrl` drops the record.
   - The record never contains credentials. Process death loses it (accepted).

### 6.3 Export (D25)
- `RedirectRepository` pre-checks total link count with one `GET /api/v1/links?limit=1` call (failing immediately with `"Export exceeds 100,000 links"` when `total > 100_000`), then follows cursor pagination at `1,000` links per page (`EXPORT_MAX_LIMIT`) with a 100-page cap (same 100,000-link ceiling; fails with `"Export exceeds 100,000 links"` if exceeded, and fails immediately on a repeated cursor).
- Pages are streamed incrementally as JSON into a staged `DocumentStore` writer on `Dispatchers.IO` inside `SettingsViewModel.viewModelScope` (R11) and committed to the SAF document only after all pages succeed. On failure or cancellation, the temp file and the created SAF document are deleted (`NonCancellable`), so no truncated or 0-byte file is left behind.

---

## 7. Mechanical Quality Gates (verified on this toolchain)

There is no CI (D13). Gates run locally through the wrapper (§3.3).

### 7.0 Gate tiers (adopted from `~/agent-playbooks/gradle-gate-speed.md`)
The previous single command ran R8 on every push. R8 alone is 180–206s, so the gate is split. No check is removed or weakened: every check still runs before work is called done.

| Tier | Command | When | Measured (4-core aarch64, ±20%) |
| :--- | :--- | :--- | :--- |
| **Fast loop** | `./gradlew :app:spotlessApply` first (never in the same invocation as compile, lint, or test tasks: nothing orders it first, and the configuration cache runs same-project tasks in parallel), then **one** of `./gradlew :app:compileDebugUnitTestKotlin` or `./gradlew :app:testDebugUnitTest --tests '<fqcn>'` | While iterating | ~4–15s each when warm |
| **Commit gate** | `./gradlew --continue :app:spotlessCheck :app:lintDebug :app:testDebugUnitTest :app:assembleDebug` | Before **every** commit | **~67s** warm after a main-source edit; ~4s no-op. `lintAnalyzeDebug` is 62s of it |
| **Full gate** | `./gradlew --continue :app:spotlessCheck :app:lintDebug :app:testDebugUnitTest :app:assembleDebug :app:compileDebugAndroidTestKotlin :app:assembleRelease` | At the end of every §10 step, **and** for any commit that touches build scripts, `gradle.properties`, the version catalog, dependencies, the manifest, `proguard-rules.pro`, resources, `app/src/androidTest/`, `@Serializable` nav routes, or reflection | **~3m12s** warm; **~6m45s** cold with no cache (measured before `compileDebugAndroidTestKotlin` was added; it is the only gate task that compiles `androidTest`) |
| **Clean check** | `git clone` the **local** repo path (not `origin`) into a fresh scratch dir; run the exact full gate command (keeping its `--continue`) plus `--no-build-cache` and no other flags; then `./gradlew clean` in the clone and delete it | At the end of every §10 step | ≈ cold full gate |

Rules for all tiers:
- **No separate compile step before a gate.** Every gate compiles.
- **`--continue` is allowed on per-commit runs,** so one run reports every failing check.
- **Fix formatting with `spotlessApply` in the fast loop,** not by re-running the gate.
- **`assembleDebug` stays in the commit gate.** It is nearly free inside the gate, because it shares compilation with lint and tests. It catches packaging problems: it is currently broken (§3.3) and no other check noticed.
- **`assembleRelease` replaces `minifyReleaseWithR8`.** It covers R8 plus resource shrinking, packaging, and `lintVitalRelease`.
- **The clean check uses `--no-build-cache`** because the shared `~/.gradle/caches/build-cache-1` can replay stale outputs after renames or deletes. §10 step 3 renames the package and deletes resources.
- **If the clean check passes only with an extra flag or a `clean` first, report it as a deviation.**

Not adopted. Each would **weaken** a gate, and the owner declined both (D21):
- `lint { ignoreTestSources = true }` would save the `lintAnalyzeDebugUnitTest`/`AndroidTest` time, 7–40s per commit gate.
- `checkReleaseBuilds = false` would save `lintVitalAnalyzeRelease`, 22–68s, in the full gate only.

### 7.1 Formatting & Compose rules: Spotless + ktlint
- Catalog: `spotless = { id = "com.diffplug.spotless", version = "8.12.0" }`. Apply with `apply false` in the root `build.gradle.kts` and apply in `app/build.gradle.kts`:
  ```kotlin
  spotless {
    kotlin {
      target("src/**/*.kt")
      ktlint("1.8.0").customRuleSets(listOf("io.nlopez.compose.rules:ktlint:0.6.10"))
    }
    kotlinGradle {
      target("*.gradle.kts")
      ktlint("1.8.0")
    }
  }
  ```
- New root `.editorconfig`:
  ```ini
  root = true

  [*.{kt,kts}]
  indent_size = 2
  max_line_length = 120
  ktlint_code_style = intellij_idea
  ktlint_function_naming_ignore_when_annotated_with = Composable
  compose_allowed_composition_locals = LocalSemanticColors
  ```
- **One-time adoption:**
  1. `./gradlew :app:spotlessApply` reformats 23 files (~680 changed lines).
  2. Fix the 7 issues it cannot auto-fix:
     - `compose:param-order-check` in `LinkFormSheet.kt`, `ImportMappingSection.kt`, `ImportResultsSection.kt`;
     - `compose:modifier-missing-check` in `RedirectApp.kt`, `LinkRowCard.kt`;
     - `compose:parameter-naming` in `ImportLinksDialog.kt`;
     - `standard:no-wildcard-imports` in `ExampleInstrumentedTest.kt`.
  3. Land this as its own commit, before the package move.
- Why this configuration: `intellij_idea` with 2-space indent had the least churn of the options measured. `ktlint_official` touched 29 files (~3,800 lines) and ktfmt Google style touched 35 files (~4,900 lines).

### 7.2 Android Lint (`android { lint { … } }`)
```kotlin
lint {
  abortOnError = true
  checkReleaseBuilds = true
  checkDependencies = false
  warningsAsErrors = false
  error += setOf(
    "UnknownIssueId",
    "HardcodedDebugMode", "ExportedContentProvider", "ExportedReceiver", "ExportedService",
    "SetJavaScriptEnabled", "TrustAllX509TrustManager", "BadHostnameVerifier",
    "UnsafeImplicitIntentLaunch", "DataExtractionRules", "UnusedResources", "ObsoleteSdkInt",
  )
  disable += setOf("GradleDependency", "NewerVersionAvailable", "AndroidGradlePluginVersion")
}
```
- Lint 9.5.3 recognizes every ID (`UnknownIssueId` is itself an error, so a typo fails the build).
- Corrections to the previous draft:
  - `CleartextTraffic` is not a lint ID; lint reported it as unknown.
  - `HardcodedText` applies only to XML layouts, and this app has none.
  - Listing `NewApi` under `warning +=` would have **downgraded** a default error.
  - `AllowBackup` is moot because `allowBackup="false"` is set.
- The network-dependent version checks are disabled so results are deterministic.
- Baseline on the target toolchain, with §3.2's resource cleanup and the `mipmap-anydpi` rename applied: the only errors are the two `LocalContextGetResourceValueCall` sites that §3.1 fixes. After that fix the block passes without a baseline file. The remaining warnings are `IconLauncherShape` ×5, `UseKtx` ×4, `ModifierParameter` ×2, and `RedundantLabel` ×1; fixing them is optional.

### 7.3 Tests: `:app:testDebugUnitTest`
- Runs the JVM tests (including `ArchitectureTest`, §2.3) and the Robolectric tests.
- **No host requirement** with Robolectric 4.18.1 (D13). On Linux aarch64 all 24 tests pass on the target toolchain: 14 JVM and 10 Robolectric. Robolectric 4.16.1 failed all 10 there ("native runtime is not supported on Linux (aarch64)").
- **Accessibility gate (D17).** A ~25-line test helper, `assertActionableNodesLabeled()`, walks `onRoot().fetchSemanticsNode()`. It fails on any enabled node that has `OnClick` or `ToggleableState` but neither `ContentDescription` nor `Text`. Each screen's Robolectric test calls it after `setContent`.
  - *Verified:* it reported `link_toggle_<slug>: no label` for `LinkRowCard` (A1) and caught an unlabeled negative-control node.
  - Compose's own `enableAccessibilityChecks()` (`ui-test-junit4-accessibility`, ATF 4.1.1) is **not** used. Compose 1.13.1 turns it into a no-op under Robolectric: its bytecode checks `Build.FINGERPRINT == "robolectric"` and logs "Accessibility checks are currently not supported by Robolectric", and a known-bad node passed. It only works in device tests, and there is no device CI (D13).

### 7.4 Release build: `:app:assembleRelease` (full gate only)
Builds the minified, resource-shrunk release APK unsigned when `KEYSTORE_PATH` is unset (verified). It fails on any missing-class or keep-rule error, a resource-shrinker problem, or a `lintVitalRelease` fatal issue.

### Removed from the previous draft
- **Detekt (1.23.8 and 2.0).** Under AGP 9's built-in Kotlin, Detekt 1.23.8 only registers the plain `detekt` task: there are no type-resolution tasks, so its coroutine rules can't run. Its default config reports 340 issues on this code, mostly `MagicNumber` and Composable naming. `compose-rules` for Detekt requires Detekt `2.0.0-alpha.7` (an alpha bundling the Kotlin 2.4.10 compiler). Formatting and Compose rules are covered by §7.1, and boundaries/catch/logging rules by §2.3.
- **Konsist/ArchUnit**, replaced by the zero-dependency `ArchitectureTest`.
- **A separate "staging" variant**, replaced by `assembleRelease` in the full gate.

---

## 8. Test Matrix

All tests live under `app/src/test/java/me/azraftaohid/redirect/`, named per feature (replacing `ExampleUnitTest.kt`/`ExampleRobolectricTest.kt`). HTTP is faked with an OkHttp application interceptor, the pattern already used in `ExampleUnitTest.importLinksChunked…`. No MockWebServer.

| Suite | Type | Must cover |
| :--- | :--- | :--- |
| `ArchitectureTest` | JVM | R2–R10 (§2.3) |
| `domain/*Test` | JVM | Existing validation/parser/importer/stats/transfer tests (moved); slash-date `+HH:MM` offset; `YYYY/MM/DD` always Y/M/D; `nn/nn/YYYY` under both `SlashDateOrder`s; `detectSlashDateOrder` (day > 12, month > 12, both → `null`, neither → `MONTH_FIRST`); client slug assignment (8 chars, unique within the file, stable across retries) |
| `RedirectApiClientTest` | JVM | Bearer + Zero Trust headers; `client.followRedirects == false`; 3xx same-host `https` → `https_redirect`; other 3xx and HTML → Access/HTML errors; 429 `Retry-After`; error envelope without `details` in the message; `PATCH` explicit `null` |
| `RedirectRepositoryTest` | JVM + `FakeCredentialStore` | bootstrap: 200 / 401 in & out of grace / 3xx / **429 and 503 keep credentials** / `IOException`; `ensureBootstrapped` once; `signOut` clears token + CF headers, `endSession` keeps CF headers; both increment `epoch` and leave no token or `principal` in `SessionState`; **`PendingImport`: created by a 401 mid-import, kept by `endSession`, not created by a cancel or `IOException`, dropped by `signOut`, by a sign-in to a different `baseUrl`, and by discard; resume re-sends from `uncertainChunk` with the same slugs and merges `partial`**; `wasReset` path; `runAuthenticated` 401; **import: 401 mid-import triggers `endSession`, an interrupted chunk is reported as uncertain, and a retry re-sends the same slugs**; export page cap error |
| `*ViewModelTest` | JVM, `kotlinx-coroutines-test` (`Dispatchers.setMain`) | Dashboard (single-flight fetch, no double fetch, empty-page step-back, buffered events, 200-character search clamp); Stats (job cancellation, error visible with stale data, period revert); Share; Settings (export survives `onCleared` of the screen scope, token list loads when the principal kind changes); Import (off-main transforms, 10 MB cap, cancel/retry idempotency, resume prompt shown only for a same-server `PendingImport`, never auto-resumed); Auth |
| `*UiTest` | Robolectric (any host) | Existing screen tests (moved); Activity-level tests inject fakes through the `AppContainer` test seam (§1 decision 2); `ActivityScenario.recreate()` keeps one repository and does not replay `ACTION_SEND`; sign-out and `endSession` clear every session ViewModel immediately (its `onCleared()` runs before `AuthScreen` shows); sign-out → sign-in yields fresh session ViewModels; `http://` warning shown; `assertActionableNodesLabeled()` on every screen (§7.3); `DailyChart` has a content description |
| `KeystoreCredentialStoreTest` | `androidTest` (device) | Round-trip; corrupted blob → `wasReset = true` and the entry deleted |
| Release smoke (manual, before each release) | Device, minified build | Sign in, navigate all four routes including Stats (validates R8 + serializable routes), create/edit/delete, import + export; a quick TalkBack pass and a 200% font-scale pass over the four routes (§5.7) |

---

## 9. Keep vs. Replace

| Area / Files | Action | What changes |
| :--- | :--- | :--- |
| `domain/util/ValidationUtils.kt`, `ShareParser.kt`, `StatsUtils.kt`, `TransferUtils.kt`, `DateUtils.kt` | **Keep** | Add `MAX_SEARCH_LENGTH = 200`; delete unused `MIN_TOKEN_EXPIRY_LEAD_MS`; `generateValidRandomSlug(length)` already accepts a length. `DateUtils` may move to `java.time` (D2) but doesn't have to; `Locale("", code)` stays |
| `domain/util/DynamicImporter.kt`, `CsvAndTimestampParser.kt` | **Keep, move to `domain/importer/`** | Slash-date offset fix, `SlashDateOrder` + `detectSlashDateOrder` (§6.1); splitting is optional |
| `domain/model/Models.kt` | **Keep** | Add `SessionState.kt` (moved from repository, plus `epoch` and `connectivityError`), `ApiErrors.kt` (exceptions moved from `data/network`), and `PendingImport.kt` (§6.2 step 6) |
| `domain/util/QrUtils.kt` | **Move** → `platform/QrCodes.kt` | Add `IOException` handling to the share/save callers. No bitmap recycling, no cache cleanup (audit §5) |
| `ui/theme/*`, `AppLogo.kt`, `AccessExpiredBanner.kt` | **Keep** | Only the ktlint Compose fixes (§7.1). No `remember` wrapping of `DateUtils` (audit §5) |
| `ui/components/LinkRowCard.kt` | **Keep, small fixes** | ktlint fix; labeled switch (A1); tag-chip role (A6) |
| `ui/components/DailyChart.kt` | **Keep, two fixes** | Bar mode: `index = floor(x / slotWidth)`; chart content description (A3). No draw-scope memoization (audit §5) |
| `ui/components/QrCodeModal.kt` | **Keep, small fix** | Route save/share through `platform/QrCodes` with `Result`; no `context.getString` in composition (lint); preview generated on `Dispatchers.Default` |
| `ui/components/LinkFormSheet.kt` | **Keep, refactor lightly** | `rememberSaveable` drafts; use shared `FocusBringIntoView`; param order fix; labeled switch rows (A1) |
| `MainActivity.kt`, `ui/RedirectApp.kt` | **Restructure** | `RedirectApplication` + `AppContainer`; `AppViewModel` with a session `ViewModelStore`; share guard (§5.4); register `android:name=".RedirectApplication"` in the manifest |
| `data/storage/SecurePreferences.kt` | **Replace** | `CredentialStore` + `KeystoreCredentialStore` (§4.1); `security-crypto` removed |
| `data/network/RedirectApiClient.kt` | **Refactor** | Remove `exportAllLinks`/`importLinksChunked` loops (→ repository) and dead `getLink()`; redirect/HTML diagnosis; no `details` in messages; private cancellable `enqueue()` helper + 16 MB response cap (D24) |
| `data/repository/RedirectRepository.kt` | **Refactor** | `ensureBootstrapped`, no credential wipe on non-401, `signOut`/`endSession`, `epoch` (incremented on sign-in and on every session end), per-chunk `runAuthenticated`, `PendingImport` (§6.2 step 6), export cap error, R9 |
| `ui/screens/auth/AuthScreen.kt` | **Refactor + `AuthViewModel`** | No repository access; saveable form; `http://` warning; the Wrangler hint shows the Dashboard KV path for deployed Workers and labels `--local` as local-dev only (`redirect/README.md:84-86`) |
| `ui/screens/dashboard/*`, `share/*`, `stats/*` | **Refactor** | §5.3 items; buffered events |
| `ui/screens/settings/*` | **Split + refactor** | `SettingsViewModel` (session actions, tokens, export) + `ImportViewModel` (§6); all I/O via `DocumentStore`; `SensitiveClipboard` for tokens; no repository parameter; slash-date toggle; Resume/Discard prompt for `PendingImport`; A1/A2/A4/A5 |
| Build files, manifest, `res/xml/*`, `proguard-rules.pro` | **Harden, clean, upgrade** | §3 in full; toolchain table (§3.1); add wrapper, Spotless, `.editorconfig`, lint block; `proguard-rules.pro` keeps no rules |
| `app/src/test/*`, `androidTest/*` | **Reorganize + expand** | §8 |

---

## 10. Implementation Order

Every step ends with the full gate and the clean check (§7.0). Commits inside a step pass the commit gate.

1. **Toolchain first (D19).** This step brings the build to the configuration verified in Appendix A:
   - check that SDK platform `android-37.1` is present (§3.1; installed on this host);
   - generate the wrapper scripts and jar (§3.3);
   - the §3.1 version table, `minSdk = 28`, and the two required lint fixes;
   - all of §3.3's build-file cleanup: AI Studio blocks, the `ksp`/`secrets`/`google-services` plugins (their compatibility with AGP 9.5.3 was never tested, so they go in this step), unused catalog entries, `logging-interceptor`, `debugConfig`, conditional release signing, and `gradle.properties`;
   - §3.4 minify and resource shrinking, so the full gate's `assembleRelease` exercises R8 from the start.

   `SecurePreferences` still uses `security-crypto` until step 5. Keep that one dependency, plus a temporary `-dontwarn com.google.errorprone.annotations.**`, until then, and delete both in step 5.

   Separate commit. Until steps 2–3 land, the gates run without `spotlessCheck` and with default lint severities.
2. `.editorconfig` + Spotless; `spotlessApply` + the 7 manual fixes (separate commit; churn is identical on the old and new toolchain).
3. Identity (§3.1) + package move to `me.azraftaohid.redirect`; manifest & resources (§3.2); metadata file deletions (§3.3); lint block (§7.2).
4. `AppContainer`/`RedirectApplication`/`AppViewModel` + session-scoped ViewModels + `ArchitectureTest`. The test holds an explicit `enabledRules` set. Each step enables the rules its own changes satisfy, so every commit stays green. Step 7 must end with all of R2–R10 enabled. This is staged adoption, not a baseline: no rule may be disabled again once enabled.
5. `CredentialStore` (removes `security-crypto` and its temporary R8 rule), bootstrap/sign-out contract, repository transfer orchestration, idempotent import, `PendingImport` (§6.2 step 6).
6. ViewModel splits (`AuthViewModel`, `ImportViewModel` with the `PendingImport` Resume/Discard prompt), `DocumentStore`, R9 cleanup, §5.3 fixes, slash-date toggle.
7. Deprecation migrations (§3.1), accessibility fixes (§5.7) + label gate, remaining UI fixes; test matrix; release smoke test.

---

## 11. Handoff Notes for `AGENTS.md` and `docs/MIGRATION.md`

Whoever writes these files must carry the following over verbatim or by reference. They are easy to lose, and each one cost measurement time to establish.

**Build gates** (source: `~/agent-playbooks/gradle-gate-speed.md`; numbers in §7.0 and Appendix A):
1. Define the four tiers of §7.0 (fast loop, commit gate, full gate, clean check) in **one** place, and make every other document link to it rather than restate it. Any copy must use identical commands. The playbook names inconsistent gate definitions across documents as a common failure.
2. Agent protocol:
   - Fast loop while iterating.
   - Commit gate before every commit; `--continue` allowed.
   - Full gate at the end of each step, and for commits that touch the trigger list in §7.0.
   - Clean check at the end of each step.
   - Never run "compile, then the gate".
3. Expected timings on this host, so later slowness can be told apart from known costs:

   | Tier | Warm | Cold |
   | :--- | :--- | :--- |
   | Commit gate | ~67s | — |
   | Full gate | ~3m12s | ~6m45s |
   | Fast loop | ~4–15s | — |

   The heavy tasks are `minifyReleaseWithR8` (180–206s), `lintAnalyzeDebug` (60–110s warm, 250s cold), and `testDebugUnitTest` (20–35s).
4. **Never weaken a gate without the owner's explicit approval.** That covers removing a task, suppressions, baselines, `@Ignore`, disabled lint IDs, `ignoreTestSources`, and `checkReleaseBuilds = false`. Moving a check between tiers is a workflow change and also needs approval.
5. Keep `kotlin.compiler.execution.strategy=daemon`. If "Could not connect to Kotlin compile daemon" appears, fix the environment. Do not reintroduce `in-process`.

**Host facts** (this machine; re-check on others):
- The SDK has `platforms;android-37.1` for the target `compileSdk` (installed, D20). No `gradle` is on `PATH`; use `./gradlew` once step 1 has added it.
- `~/.gradle/init.d/ramdisk.gradle.kts` relocates every build directory to `/mnt/fastdisk/coder/<rootProjectName>-<hash>/` (tmpfs). Look there for reports, APKs, and test XML.
  - A fresh clone gets its **own** relocated directory. Run `./gradlew clean` in the clone before deleting it, or the RAM disk fills up.
- `~/.bashrc` exports `JAVA_HOME` and `ANDROID_HOME` above its interactive guard, and `~/.gradle/gradle.properties` sets `org.gradle.java.home=/home/coder/.jdks/jbr-21.0.11`. Both are already done; they are playbook item G.
- The host is shared, 4-core aarch64. Never `pkill java`/`pkill GradleWrapperMain`. Stop only daemons you started: check the PID's parentage, or `currentDir` in `~/.gradle/daemon/<ver>/daemon-<pid>.out.log`.
- When timing builds, make every edit unique (random token), and treat `FROM-CACHE` runs as non-measurements.

**Not applicable from the playbook:** Detekt in the commit gate (Detekt is excluded, §7), and KSP/Room cost (neither is used).

---

## Appendix A: Verification performed for this revision

All runs used throwaway copies of the repo in the session scratchpad, on Linux aarch64 with JBR 21.0.11. Repo changes are limited to this file and `gradle/wrapper/gradle-wrapper.properties` (→ 9.9.3, D15). Android platform 37.1 was downloaded into an isolated scratch SDK; the user's SDK was not touched.

**2026-12-10, target toolchain** (Gradle 9.9.3, AGP 9.5.3, Kotlin 2.5.0, compileSdk 37.1, versions per §3.1, with §3.2/§3.3 cleanup and `minSdk 28` applied):

| Check | Result |
| :--- | :--- |
| `:app:testDebugUnitTest` | 24/24 pass (14 JVM + 10 Robolectric 4.18.1) on aarch64 |
| `:app:lintDebug` with the §7.2 block | 2 errors, both `LocalContextGetResourceValueCall` (`AuthScreen.kt:485`, `QrCodeModal.kt:82`); warnings: `IconLauncherShape` 5, `UseKtx` 4, `ModifierParameter` 2, `RedundantLabel` 1; no `UnknownIssueId` |
| `:app:minifyReleaseWithR8` | Passes with **no** OkHttp rules (OkHttp 5.5.1); unsigned |
| `:app:assembleDebug` | Passes once `debugConfig` is removed |
| Spotless + ktlint 1.8.0 + compose-rules 0.6.10 | Same 23 files / 683 lines / 7 manual fixes as on the old toolchain |
| Gradle deprecations | None printed with AGP 9.5.3 (`--warning-mode=all`) |
| Kotlin compiler warnings | Deprecations listed in §3.1 (`LocalClipboardManager`, `PasswordVisualTransformation`, `Icons.Filled.Sort/Logout`, test `createComposeRule`) |
| Compose `enableAccessibilityChecks()` under Robolectric | No-op by design: a known-bad 20dp unlabeled clickable passed; bytecode logs "not supported by Robolectric" |
| `assertActionableNodesLabeled()` prototype | Flags `LinkRowCard`'s switch and the negative control; touch bounds of a 20dp clickable measured at 48dp |
| Gradle 9.9.3 with the **current** repo (AGP 9.1.1) | `testDebugUnitTest` and `lintDebug` pass; prints Gradle 10 deprecations from AGP 9.1.1; `assembleDebug` fails only on the pre-existing missing `debug.keystore` |
| `org.gradle.tooling.parallel` | Introduced in Gradle 9.4.0; Gradle docs recommend setting it explicitly |
| `:app:assembleRelease` with conditional signing, no `KEYSTORE_PATH` | Passes; produces `app-release-unsigned.apk` |

**2026-12-10, gate timings** (target toolchain; 4-core aarch64, 24 GB, low load; Gradle daemon warm unless noted; every edit a unique token):

The source still had the 7 Spotless and 2 lint findings that §7.1/§3.1 fix, so these runs end in `BUILD FAILED` under `--continue`. Lint and the other tasks still ran in full; every task listed in each profile executed.

| Scenario | Wall | Top tasks |
| :--- | :--- | :--- |
| Cold full gate, `--no-daemon --no-build-cache`, `in-process` Kotlin | 6m45s (110 tasks executed) | `lintAnalyzeDebug` 247s, `minifyReleaseWithR8` 206s, `mergeExtDexDebug` 157s, `compileDebugKotlin` 121s, `lintVitalAnalyzeRelease` 68s, `compileReleaseKotlin` 60s, `testDebugUnitTest` 35s |
| Commit gate after a main edit, `in-process` | 1m52s | `lintAnalyzeDebug` 100s, `lintAnalyzeDebugUnitTest` 26s, tests 26s, `compileDebugKotlin` 8.8s |
| Commit gate after a main edit, `daemon` | 1m07s | `lintAnalyzeDebug` 62s, tests 19s, `compileDebugKotlin` 2.9s |
| Full gate after a main edit, `daemon` | 3m12s | `minifyReleaseWithR8` 180s, `lintAnalyzeDebug` 110s, tests 35s, `lintVitalAnalyzeRelease` 22s |
| Commit gate, no-op | 4s | — |
| Fast loop: `compileDebugUnitTestKotlin` / one test class | 4s / 4s | — |
| `compileDebugKotlin` only, one-file ABI change, ×2 | `daemon` 2.9s/2.6s; `in-process` 4.5s/3.3s | Both log "Incremental compilation completed"; no "non-incremental" line |

The commit-gate difference between the two strategies (1m52s vs 1m07s) is mostly lint variance on a shared host. Only the 8.8s → 2.9s compile delta is attributable to the strategy.

**2026-12-09, original toolchain** (Gradle 9.3.1, AGP 9.1.1, Kotlin 2.2.10, platform 36.1):

| Check | Result |
| :--- | :--- |
| `:app:testDebugUnitTest` (unchanged code) | 14/14 JVM pass; 10/10 Robolectric 4.16.1 fail only on the aarch64 native-runtime limitation (fixed by 4.18.1) |
| `:app:lintDebug` (unchanged code) | 0 errors; 14 `UnusedResources` warnings, 4 `UseKtx`, 5 `IconLauncherShape`, plus version-check warnings |
| Lint block (§7.2) | Compiles under AGP 9.1.1 DSL; every listed ID recognized; `CleartextTraffic` reported as `UnknownIssueId` |
| `minSdk = 28` + `usesCleartextTraffic="true"` | Builds; only new lint finding is `ObsoleteSdkInt` on `mipmap-anydpi-v26`; no cleartext warning |
| `:app:minifyReleaseWithR8` with `isMinifyEnabled`/`isShrinkResources` | OkHttp 4.10: fails without rules (optional TLS classes + Tink errorprone); passes with the three OkHttp `-dontwarn` rules + Tink dontwarn; no signing needed |
| Spotless 8.12.0 + ktlint 1.8.0 + compose-rules 0.6.10 | Works with configuration cache; churn measured per §7.1 |
| Detekt 1.23.8 | Runs (plain `detekt` task only); 340 default-config issues |
| `ArchitectureTest` prototype | Flags the audit's violations; logging rule passes |
| Version lookups | Spotless 8.12.0, ktlint 1.8.0, compose-rules 0.6.10 (Detekt build requires Detekt 2.0.0-alpha.7), Detekt plugin 1.23.8 / 2.0.0-alpha.7, security-crypto 1.1.0 (deprecated), OkHttp latest 5.5.1 |
