# Migration Checklist: Redirect for Android

This checklist turns [TARGET_BLUEPRINT.md](TARGET_BLUEPRINT.md) §10 into commit-sized work. The 7 steps and their order are fixed.
`§` refers to sections of the blueprint.

**Gates:** tier names (Fast loop, Commit gate, Full gate, Clean check) refer to the definitions in [`AGENTS.md` §2](../AGENTS.md).
They are not restated here.
- Every commit passes the Commit gate. A commit that touches a Full-gate trigger passes the Full gate.
- Every step ends with the Full gate **and** the Clean check, both green, before the next step starts.

**Temporary gate deltas (the only allowed ones):**

| Phase | Gates differ from `AGENTS.md` by |
| :--- | :--- |
| Step 1, before the wrapper exists | No `./gradlew` exists. Run the cached Gradle 9.3.1 binary (`AGENTS.md` §2) only to generate the wrapper |
| Step 1 | Fast loop: skip `:app:spotlessApply`. Commit gate, Full gate, Clean check: omit `:app:spotlessCheck`. Neither task exists yet. Lint runs with default severities (no §7.2 block) |
| Step 2 | `:app:spotlessApply`/`:app:spotlessCheck` are in from the Spotless commit onward. Lint still runs with default severities |
| Step 3 onward | No delta. Run every gate exactly as `AGENTS.md` defines it |

An item that §10 doesn't place in a specific step goes with the step whose files it already touches, as noted inline.
Keep it in that step. Do not pull it forward.

**Scope lists** name every file a step must touch, including call sites and tests that only change because of a move or
rename. Touching a listed file to keep the build green is in scope. Refactoring it beyond the checklist is not.

---

## Step 1: Toolchain first (D19)

**Goal:** Bring the build to the verified target toolchain (Appendix A) with R8 active, so every later gate tests the final build setup.

**Scope:**
- `gradlew`, `gradlew.bat`, `gradle/wrapper/gradle-wrapper.jar`, `gradle/wrapper/gradle-wrapper.properties`
- root and `app/` `build.gradle.kts`
- `gradle/libs.versions.toml`, `gradle.properties`
- `app/proguard-rules.pro`
- `AuthScreen.kt:485`, `QrCodeModal.kt:82`

**Checklist:**
- [ ] Confirm that SDK `platforms;android-37.1` is present in `~/Android/Sdk` (§3.1). If it's missing, stop and ask.
- [ ] **Generate the wrapper before changing any build file**, so the cached 9.3.1 binary configures the build it supports:
      `gradle wrapper --gradle-version 9.9.3 --gradle-distribution-sha256-sum 4f2135b741f272acc88c168a52202a0a63fceee0cd61ee753da79694cd2b1e4b`.
- [ ] Apply the §3.1 version table: AGP 9.5.3, Kotlin 2.5.0, Compose BOM 2026.12.00, navigation 2.10.2, lifecycle 2.11.1,
      activity 1.13.0, core-ktx 1.19.1, coroutines 1.11.0, serialization 1.13.0, OkHttp 5.5.1, ZXing 3.5.4, Robolectric 4.18.1,
      junit 4.13.2, ext-junit 1.3.0, espresso 3.7.0.
      Set `compileSdk { version = release(37) { minorApiLevel = 1 } }`, `minSdk = 28`, and keep `targetSdk = 36`.
- [ ] Fix the two `LocalContextGetResourceValueCall` lint errors: `AuthScreen.kt:485` and `QrCodeModal.kt:82`.
      Use `stringResource` before launching, or `LocalResources.current`.
- [ ] Clean up the §3.3 build files:
  - [ ] remove the AI Studio comments;
  - [ ] remove the `debugConfig` signing config;
  - [ ] remove the `secrets { }` and `googleServices { }` blocks and the `com.google.gms` import;
  - [ ] remove the `ksp`/`secrets`/`google-services` plugins (app + root aliases);
  - [ ] remove `logging-interceptor` and the commented-out dependencies;
  - [ ] remove the catalog entries that no longer have a consumer.
- [ ] **Keep** `androidx.security:security-crypto`. `SecurePreferences` needs it until Step 5.
- [ ] Add release signing from `KEYSTORE_PATH`/`STORE_PASSWORD`/`KEY_ALIAS`/`KEY_PASSWORD`. Assign it to `release` only when `KEYSTORE_PATH` is set.
- [ ] `gradle.properties`:
  - [ ] delete `googleServices.missing.passthrough=true`;
  - [ ] replace `in-process` and its comment with `kotlin.compiler.execution.strategy=daemon`;
  - [ ] keep the caching, configuration-cache, parallel, tooling.parallel, and `workers.max=4` flags.
- [ ] §3.4: `isMinifyEnabled = true`, `isShrinkResources = true`, keep `proguard-android-optimize.txt`.
- [ ] `proguard-rules.pro`: remove every rule except a temporary `-dontwarn com.google.errorprone.annotations.**` (deleted in Step 5).
- [ ] Re-run the same `wrapper` task through `./gradlew`, so the committed scripts and jar come from 9.9.3 itself.
      Verify that `gradle-wrapper.properties` has 9.9.3 and the `distributionSha256Sum`.
- [ ] **Land all of Step 1 as one commit.** Before it is complete, no intermediate state can pass the Commit gate:
  - `assembleDebug` needs `debug.keystore`;
  - Robolectric 4.16.1 fails on aarch64;
  - `assembleRelease` needs `my-upload-key.jks`.

**Exit gate:** Full gate + Clean check, with the Step 1 delta.
- `testDebugUnitTest` passes 24/24 on aarch64.
- `assembleRelease` produces `app-release-unsigned.apk` without a keystore.
- No Gradle deprecation output.

---

## Step 2: Formatting adoption (D14)

**Goal:** Adopt Spotless + ktlint and land the one-time reformat as a standalone commit before the package move.

**Scope:**
- root `.editorconfig` (new)
- `spotless` in the catalog, root `build.gradle.kts` (`apply false`), and `app/build.gradle.kts`
- the 23 reformatted source files and the 7 manual-fix files
- the call sites of any renamed parameter: `ImportLinksDialog(…)` in `SettingsScreen.kt` and `ExampleRobolectricTest.kt`

**Checklist:**
- [ ] Add `.editorconfig` exactly as in §7.1.
- [ ] Add the Spotless 8.12.0 plugin and the `spotless { kotlin { … } kotlinGradle { … } }` block from §7.1
      (ktlint 1.8.0, `io.nlopez.compose.rules:ktlint:0.6.10`).
- [ ] Run `spotlessApply` (Fast loop). Expect ~23 files and ~680 lines. Much larger churn means a wrong config: stop.
- [ ] Fix the 7 issues by hand. Do not suppress them.
  - [ ] `compose:param-order-check` in `LinkFormSheet.kt`, `ImportMappingSection.kt`, `ImportResultsSection.kt`;
  - [ ] `compose:modifier-missing-check` in `RedirectApp.kt`, `LinkRowCard.kt`;
  - [ ] `compose:parameter-naming` in `ImportLinksDialog.kt` (`onFileLoaded`): update its named-argument call sites too;
  - [ ] `standard:no-wildcard-imports` in `ExampleInstrumentedTest.kt`.
- [ ] Commit formatting only, with no behavior or package changes.

**Exit gate:** Full gate + Clean check, with the Step 2 delta. `spotlessCheck` is green.

---

## Step 3: Identity, package move, manifest & lint

**Goal:** Move to `me.azraftaohid.redirect`, clean up the manifest and resources, and turn on the §7.2 lint block, so the gates reach their final form.

**Scope:**
- `app/build.gradle.kts` (`namespace`, `applicationId`, `lint { }`)
- every source set under `com/example` → `me/azraftaohid/redirect` (`main`, `test`, `androidTest`)
- `AndroidManifest.xml`, `res/xml/data_extraction_rules.xml`, `res/xml/backup_rules.xml`
- `res/mipmap-anydpi-v26/`, `res/values/colors.xml`, `strings.xml`
- `metadata.json`, `.env.example`, `public/assets/aistudio/repomix-output_7e566c0a.xml`

**Checklist:**
- [ ] Set `namespace` and `applicationId` to `me.azraftaohid.redirect`.
- [ ] Move every source set and update the `package` lines and imports. The FileProvider authority and `QrUtils` follow `applicationId` automatically.
- [ ] Manifest: `android:allowBackup="false"`, `android:usesCleartextTraffic="true"`. No `network_security_config.xml`, no `ACTION_VIEW` filters.
- [ ] Backup rules: exclude `sharedpref` in both `<cloud-backup>` and `<device-transfer>`, and in `backup_rules.xml`.
- [ ] Rename `res/mipmap-anydpi-v26/` → `res/mipmap-anydpi/`.
- [ ] Delete the 14 unused resources: `colors.xml` (7 colors), `form_no_changes`, `links_copied_toast`, `auth_kv_grace_warning`,
      and `import_summary_{created,updated,skipped,failed}`.
- [ ] Delete `metadata.json`, `.env.example`, and the AI Studio repomix XML.
- [ ] Add the §7.2 `lint { }` block verbatim. It must pass with no baseline file.

**Exit gate:** Full gate + Clean check, with no delta from here on.
The `--no-build-cache` clean check is mandatory here because of the renames and deletes.

---

## Step 4: AppContainer, session scope, ArchitectureTest

**Goal:** Replace the per-Activity object graph with one `AppContainer` and session-scoped ViewModels, and start enforcing package rules mechanically.

**Scope:**
- `RedirectApplication.kt`, `AppContainer.kt` (new), `MainActivity.kt`, the manifest `android:name`
- `ui/RedirectApp.kt`, `ui/AppViewModel.kt` (new)
- `domain/model/SessionState.kt` (moved out of `data/repository/RedirectRepository.kt`)
- `domain/model/ApiErrors.kt` (moved out of `data/network/RedirectApiClient.kt`)
- `data/repository/RedirectRepository.kt` (`epoch`; the `logout()` and `runAuthenticated` 401 paths)
- import updates for the moved types: `ui/screens/auth/AuthScreen.kt`, `ui/screens/settings/SettingsScreen.kt`,
  `ui/screens/settings/SettingsViewModel.kt`, `ExampleRobolectricTest.kt`
- `app/src/test/java/me/azraftaohid/redirect/ArchitectureTest.kt` (new), a new session `*UiTest` file

**Checklist:**
- [ ] `RedirectApplication` creates `AppContainer` through `open fun createContainer()`. Register `android:name=".RedirectApplication"`.
- [ ] `AppContainer(context, httpInterceptor = null)` holds the singletons and `viewModelFactory { initializer { … } }`
      (test seam, §1 decision 2). Step 5 adds the `credentialStore` override and Step 6 the `documentStore` override.
      `LinkStatsViewModel` gets `linkId` via `createSavedStateHandle().toRoute<StatsRoute>()`.
- [ ] Move `SessionState` to `domain/model/` and add `epoch` and `connectivityError`. Move the exception types
      (`RedirectApiException`, `AccessSessionExpiredException`, `ImportChunkException`) to `domain/model/ApiErrors.kt`.
- [ ] `AppViewModel` holds a session `ViewModelStore` keyed by `epoch`, clears it on an epoch change and in `onCleared()`,
      and provides it as `LocalViewModelStoreOwner` around `AuthScreen` and the `NavHost`. Keep `rememberNavController()`
      inside the authenticated branch.
- [ ] Bootstrap moves from `RedirectApp`'s `LaunchedEffect(Unit)` into `AppViewModel`, called once in `init`.
      `AppViewModel` survives `recreate()`, so rotation no longer re-verifies. Step 5 replaces this call with `ensureBootstrapped()`.
- [ ] `epoch` (D22, §1 decision 4):
  - [ ] Increment it only where `isAuthenticated` actually flips (false→true or true→false). Bootstrap re-runs and
        warnings never change it.
  - [ ] Both existing session-end paths, `logout()` and the 401 branch of `runAuthenticated`, already build a fresh
        `SessionState(...)`. Keep that, but pass `epoch = it.epoch + 1`. The constructor default `0` would reset the counter.
- [ ] `RedirectApp` keeps a temporary `repository` parameter for `AuthScreen` and `SettingsScreen`. Step 6 removes it.
- [ ] `MainActivity`: edge-to-edge host, no repository construction, and the §5.4 share guard
      (`savedInstanceState == null` and not `FLAG_ACTIVITY_LAUNCHED_FROM_HISTORY`; save the pending `SharedPayload` until consumed).
- [ ] Add `ArchitectureTest` (§2.3) with an explicit `enabledRules` set.
      Expected to pass now: **R3, R4, R5, R6, R7, R10**; enable them. R2 (`QrUtils`), R8 (the temporary `repository`
      parameter), and R9 (generic catches) wait for Step 6. Record each disabled rule with that step.
- [ ] Add §8 UI tests through the test seam (fake HTTP interceptor):
  - [ ] `ActivityScenario.recreate()` keeps one repository, does not re-run bootstrap, and doesn't replay `ACTION_SEND`;
  - [ ] sign-out clears every session ViewModel immediately (`onCleared()` runs before `AuthScreen` shows);
  - [ ] sign-out → sign-in yields fresh session ViewModels.

**Exit gate:** Full gate + Clean check. `enabledRules` contains R3, R4, R5, R6, R7, and R10. No enabled rule is disabled later.

---

## Step 5: CredentialStore, session contract, repository transfers, idempotent and resumable import

**Goal:** Make credentials fail-closed, implement the bootstrap and sign-out/end-session contract, and move transfers into the repository with idempotent, resumable retries.

**Scope:**
- `data/storage/` (`SecurePreferences.kt` → `CredentialStore.kt`)
- `data/repository/RedirectRepository.kt`, `data/network/RedirectApiClient.kt`
- `domain/model/PendingImport.kt` (new), `domain/util/Coroutines.kt` (new: `runSuspendCatching`)
- `AppContainer.kt`, `ui/AppViewModel.kt`
- `ui/screens/settings/SettingsViewModel.kt` (`logout`, export, import, `ImportChunkException` call sites)
- `ui/screens/settings/SettingsScreen.kt` (sign-out and Zero Trust saves go through `SettingsViewModel`)
- the catalog and `app/build.gradle.kts` (`security-crypto`), `proguard-rules.pro`
- tests:
  - `RedirectRepositoryTest`, `RedirectApiClientTest`, `FakeCredentialStore`, the session `*UiTest`;
  - `ExampleRobolectricTest.kt` (`SecurePreferences(context)` → `FakeCredentialStore`);
  - `ExampleUnitTest.kt` (move the `api.importLinksChunked` test to `RedirectRepositoryTest`);
  - `androidTest/.../KeystoreCredentialStoreTest`.

**Checklist:**
- [ ] Add `domain/util/Coroutines.kt` with `runSuspendCatching`. Write every new or rewritten repository path R9-clean with it.
- [ ] Add `CredentialStore` + `KeystoreCredentialStore` (§4.1): fail-closed, `wasReset`, no plaintext fallback, no migration code.
      `AndroidKeyStore` is touched only inside `load`/`save`/`clear`. Add the `credentialStore` override to `AppContainer`.
- [ ] Delete `SecurePreferences`, the `security-crypto` dependency and catalog entry, and the temporary errorprone `-dontwarn`.
      `proguard-rules.pro` must then hold no rules.
- [ ] Main thread (§5.5):
  - [ ] the repository constructor stops calling `loadConfig()`; the initial load happens inside `ensureBootstrapped()`;
  - [ ] `connect`, `signOut`, `endSession`, and `updateZeroTrustHeaders` become `suspend` and run `CredentialStore` on `Dispatchers.IO`;
  - [ ] `SettingsScreen` calls them through `SettingsViewModel`, never directly.
- [ ] Bootstrap (§5.1):
  - [ ] `ensureBootstrapped()` runs once per process, and `AppViewModel` calls it in place of the Step 4 call;
  - [ ] the outcomes follow §5.1: non-401 failures never clear credentials;
  - [ ] when `principal == null`, `AppViewModel` re-runs `verifyAuth` after the next successful authenticated request.
- [ ] `signOut()` / `endSession(reason)` follow §5.2 exactly. Each runs one `withContext(NonCancellable + Dispatchers.IO)` block:
      clear the credentials, then the fresh `SessionState` with `epoch = old + 1`. Revoking the in-use token calls `signOut()`.
- [ ] `RedirectApiClient`:
  - [ ] the `https_redirect` and HTML diagnosis (§4.2);
  - [ ] messages without `details`;
  - [ ] remove the `exportAllLinks`/`importLinksChunked` loops and the dead `getLink()`.
- [ ] Repository transfers:
  - [ ] `exportAll()` with the 200-page cap error;
  - [ ] `importLinks()` in chunks of 200, each in `runAuthenticated`, throwing `ImportInterruptedException(partial, processedCount, uncertainChunk)`.
  - [ ] Update `SettingsViewModel`'s call sites to the new names and exception.
- [ ] Assign 8-char client slugs before upload and store them in `uploadItems`. Retries reuse them (§6.2).
      The assignment moves into `ImportViewModel` in Step 6.
- [ ] `PendingImport` (§6.2 step 6, D23):
  - [ ] `runAuthenticated` gains `beforeSessionEnd: () -> Unit`. `importLinks()` uses it to write the record before `endSession()`
        changes `epoch`. A cancel, an `IOException`, or a 5xx creates none.
  - [ ] Expose `StateFlow<PendingImport?>`, `resumePendingImport(onProgress)`, and `discardPendingImport()`.
  - [ ] `endSession()` keeps the record. `signOut()` and a sign-in to a different `baseUrl` drop it. Completion clears it.
  - [ ] Keep it in memory only, with no credentials. The Resume/Discard UI lands in Step 6.
- [ ] Tests (§8):
  - [ ] `RedirectRepositoryTest` rows: bootstrap outcomes; `signOut`/`endSession` clearing, `epoch + 1`, no `principal` left;
        the `PendingImport` cases; the moved chunking test;
  - [ ] the `RedirectApiClientTest` rows;
  - [ ] the session `*UiTest`: `endSession` clears session ViewModels immediately;
  - [ ] `KeystoreCredentialStoreTest` (`androidTest`).
- [ ] `ArchitectureTest`: no new rule is expected. Every rule enabled in Step 4 stays green.

**Exit gate:** Full gate + Clean check.
No `security-crypto`, Tink, or `-dontwarn` remains, and R8 passes with an empty `proguard-rules.pro`.

---

## Step 6: ViewModel splits, DocumentStore, R9, §5.3, slash dates

**Goal:** Take all repository and I/O access out of composables, remove generic catches, and fix the coroutine and state bugs.

**Scope:**
- `ui/screens/auth/` (+ `AuthViewModel`)
- `ui/screens/settings/` (+ `SettingsViewModel` split, `ImportViewModel`)
- `ui/screens/dashboard/`, `ui/screens/stats/`, `ui/screens/share/`
- `ui/components/LinkFormSheet.kt`, `ui/components/FocusBringIntoView.kt` (new), `ui/components/QrCodeModal.kt`
- `platform/DocumentStore.kt` (new), `platform/QrCodes.kt` (moved from `domain/util/QrUtils.kt`)
- `domain/importer/` (moved from `domain/util/`), `domain/util/ValidationUtils.kt`
- `AppContainer.kt` (`documentStore` override, `AuthViewModel`/`ImportViewModel` initializers)
- `ui/RedirectApp.kt` and `MainActivity.kt` (drop the temporary `repository` parameter)
- `data/repository/RedirectRepository.kt` (remaining R9 catches)
- tests: the matching `*ViewModelTest`/`domain/*Test` files; import updates in `ExampleUnitTest.kt` and
  `ExampleRobolectricTest.kt` for the moved `QrUtils`, `DynamicImporter`, and `CsvAndTimestampParser`

**Checklist:**
- [ ] `AuthViewModel`:
  - [ ] the ping logic moves out of `AuthScreen`;
  - [ ] no repository access from the screen;
  - [ ] the Wrangler hint follows §9.
  - [ ] Non-secret form fields live in ViewModel state or `rememberSaveable`.
  - [ ] **Secret fields** (API token, CF client secret) stay in the composable (`rememberSaveable`) and pass to the ViewModel on submit.
        R7 bans `androidx.compose.*` in ViewModels, and Step 7 moves these fields to `rememberTextFieldState()`.
- [ ] The persistent `http://` warning appears on **both** `AuthScreen` and `SettingsScreen` (§4.2).
- [ ] Extract `ui/components/FocusBringIntoView.kt` from the duplicated `BringIntoViewRequester` blocks in `AuthScreen`,
      `LinkFormSheet`, and `ShareScreen` (§2.1, §9; audit §3.5).
- [ ] `SettingsViewModel`: session actions, tokens, and export in `viewModelScope`, with the JSON built on `Dispatchers.Default`.
  - [ ] Add the "Re-verify" action (§5.1).
  - [ ] Fix `loadTokensIfNeeded` so that tokens load when `canManageTokens` flips false→true (audit §3.1).
- [ ] `ImportViewModel`: the 10 MB `DocumentStore` read, off-main transforms, the previous transform job cancelled, and slug assignment from Step 5.
      Remove the screen's repository parameter and the 50,000-character branch.
- [ ] Import reporting (§6.2 steps 4–5):
  - [ ] rows from `uncertainChunk` that come back `skipped` show as "already imported (interrupted attempt)";
  - [ ] the results table shows the assigned slugs.
- [ ] Resume prompt (§6.2 step 6, D23):
  - [ ] `SettingsScreen` renders "Resume import (N of M rows done)" with Resume/Discard, only for a same-`baseUrl` `PendingImport`.
  - [ ] `ImportViewModel` backs it. Resume opens `ImportLinksDialog` to show progress and the merged report.
  - [ ] No import state goes into `SettingsViewModel`, and nothing resumes automatically.
- [ ] `DocumentStore` + `ContentResolverDocumentStore` return `Result` and catch only `IOException`/`SecurityException`.
      No `ContentResolver` call stays in a composable.
- [ ] Move `QrUtils` → `platform/QrCodes.kt` with `Result`-returning save/share. Move `DynamicImporter`/`CsvAndTimestampParser` → `domain/importer/`.
- [ ] R9: replace every remaining generic catch and `runCatching` in `ui/` and `data/repository/` with specific types or `runSuspendCatching`.
- [ ] §5.3:
  - [ ] Dashboard: single `fetchJob`, no double fetch, empty-page step-back, `MAX_SEARCH_LENGTH = 200`;
  - [ ] Stats: `loadJob`, loading and error states visible over stale data, period revert;
  - [ ] events via `Channel(BUFFERED).receiveAsFlow()`;
  - [ ] saveable drafts (secrets as above).
- [ ] Slash dates (§6.1): `SlashDateOrder` toggle, `detectSlashDateOrder`, the `[+-]HH:MM` offset applied.
- [ ] Delete the unused `MIN_TOKEN_EXPIRY_LEAD_MS`.
- [ ] Add the §8 `*ViewModelTest` and `domain/*Test` rows for this step's changes, including:
  - [ ] the token-list-loads-on-principal-change case;
  - [ ] the Import resume-prompt cases.
- [ ] Enable **R2, R8, R9**, so all of R2–R10 are enabled.

**Exit gate:** Full gate + Clean check. `ArchitectureTest` enforces all of R2–R10 with nothing disabled.

---

## Step 7: Deprecations, accessibility, test matrix, release smoke

**Goal:** Finish the release: migrate deprecations, close the accessibility findings behind a test gate, complete the §8 matrix, and verify the minified build on a device.

**Scope:**
- every screen and component touched by §3.1 deprecations and §5.7 A1–A6
- `platform/SensitiveClipboard.kt` (new)
- `ui/components/DailyChart.kt`
- all test sources (replacing `ExampleUnitTest.kt`/`ExampleRobolectricTest.kt`)
- the `assertActionableNodesLabeled()` helper

**Checklist:**
- [ ] Migrate the deprecations:
  - [ ] `LocalClipboardManager` → `LocalClipboard` (6 screens);
  - [ ] `PasswordVisualTransformation` → `OutlinedSecureTextField` with `rememberTextFieldState()` (the composable-held secret fields from Step 6);
  - [ ] `Icons.Filled.Sort`/`Logout` → `Icons.AutoMirrored.Filled.*`;
  - [ ] tests → `androidx.compose.ui.test.junit4.v2.createComposeRule`.
- [ ] Add `platform/SensitiveClipboard.kt` and use it for the stored-token and revealed-token copies in Settings.
- [ ] Accessibility A1–A6 (§5.7):
  - [ ] labeled toggleable switch rows (`LinkRowCard`, `LinkFormSheet`, `ImportLinksDialog`);
  - [ ] expand/collapse state;
  - [ ] the `DailyChart` description;
  - [ ] 18× `height(48.dp)` → `heightIn(min = 48.dp)`;
  - [ ] "Show token"/"Hide token";
  - [ ] tag-chip role.
- [ ] Add the `assertActionableNodesLabeled()` helper (§7.3) and call it after `setContent` in a Robolectric test for each of:
      `AuthScreen`, `DashboardScreen`, `ShareScreen`, `SettingsScreen`, `LinkStatsScreen`, `LinkFormSheet`,
      `ImportLinksDialog`, `QrCodeModal`, and `LinkRowCard`. Add the screen tests that don't exist yet.
- [ ] `DailyChart` hit-testing, **bar mode only** (`isBarMode`, ≤ 30 points):
  - [ ] `index = floor(x / slotWidth)`, clamped to `0..points.lastIndex`;
  - [ ] line mode keeps its current mapping.
- [ ] Complete every §8 row, with tests named per feature under `app/src/test/java/me/azraftaohid/redirect/`.
- [ ] `ArchitectureTest`: all of R2–R10 still enabled (done in Step 6).
- [ ] Release smoke test (manual, minified build) on the emulators listed in `AGENTS.md` §2:
      Android 10 (`127.0.0.1:5557`) and Android 11 (`127.0.0.1:5556`).
  - [ ] Ask the owner to make Android 17 (`atlas-1:5517`) available, and run the test there too if they can.
  - [ ] Never use `emulator-5554` or `127.0.0.1:5555`.
  - [ ] An unsigned APK does not install, so sign a **copy** of the Full gate's `app-release-unsigned.apk` with the default debug
        key: `~/Android/Sdk/build-tools/36.0.0/apksigner sign --ks ~/.android/debug.keystore --ks-key-alias androiddebugkey
        --ks-pass pass:android --key-pass pass:android --out <scratch>/app-release-debugsigned.apk <unsigned apk>`.
        This throwaway signature is owner-approved for emulator testing only.
    - Keep the signed APK outside the repo, and never commit or distribute it.
    - Never add it to the Gradle signing config.
    - The minified code under test is identical to the release build; only the signature differs.
  - [ ] Checklist:
    - sign in;
    - all four routes, including Stats;
    - create, edit, and delete;
    - import and export;
    - a TalkBack pass;
    - a 200% font-scale pass.
  - [ ] The emulators have no TalkBack, so hand that pass to the owner unless the Android 17 device has it.
  - [ ] Report the results per device. Do not mark Step 7 complete until the owner confirms them.

**Exit gate:** Full gate + Clean check.
- No deprecation warnings from §3.1 remain.
- `ArchitectureTest` enforces R2–R10 with nothing disabled.
- `assertActionableNodesLabeled()` passes on every component listed above.
- The owner has confirmed the smoke test.
