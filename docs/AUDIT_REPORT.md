# Technical Audit Report: Redirect for Android

> **Scope:** Read-only audit of `~/project/redirect-android` as it exists today. The companion backend repository (`~/project/redirect`) was inspected strictly read-only to verify API contract alignment; no backend audit or backend changes are included.
> **Evidence standard:** All claims cite exact `file_path:line_number` references relative to `~/project/redirect-android` (with `redirect/` prefix where citing the read-only backend contract). Verified code facts are separated from inferences throughout.
> **Revision (2026-12-09):** Every finding was re-verified line-by-line against the code and backend contract. False positives and over-engineered items were removed, severities were recalibrated, mechanisms were corrected where the original reasoning was wrong, and missed issues were added (marked **[NEW]**). See §5 for the full verification log.

---

## 1. Stack & Repo Inventory

### Language, SDKs & Build Toolchain
- **Language:** Kotlin `2.2.10` (`gradle/libs.versions.toml:11`), Java 11 source/target compatibility (`app/build.gradle.kts:59-62`). No Java source files exist in `app/src`.
- **Android Gradle Plugin & Gradle:** AGP `9.1.1` (`gradle/libs.versions.toml:2`), Gradle Wrapper `9.3.1` (`gradle/wrapper/gradle-wrapper.properties:3`), single module `:app` (`settings.gradle.kts:27`).
- **Android SDK Levels (`app/build.gradle.kts:14-21`):**
  - `compileSdk`: API `36` (`minorApiLevel = 1`)
  - `targetSdk`: `36`
  - `minSdk`: `24` (Android 7.0)
  - `versionCode = 1`, `versionName = "1.0"`
  - `namespace = "com.example"` (`app/build.gradle.kts:13`)
  - `applicationId = "com.aistudio.redirect.v7k2m"` (`app/build.gradle.kts:17`)
- **UI Setup:** Jetpack Compose via `org.jetbrains.kotlin.plugin.compose` (`app/build.gradle.kts:5`), Compose BOM `2024.09.00` (Compose UI 1.7.x, Material3 1.3.x; `gradle/libs.versions.toml:12`), Material 3 (`app/build.gradle.kts:97`), `material-icons-core` and `material-icons-extended` (`app/build.gradle.kts:95-96`), edge-to-edge enabled in `MainActivity.onCreate` (`app/src/main/java/com/example/MainActivity.kt:25`).

### Active Dependencies (`app/build.gradle.kts:86-139`, `gradle/libs.versions.toml:1-111`)
| Category | Library / Version | Usage Status |
| :--- | :--- | :--- |
| **Networking** | `com.squareup.okhttp3:okhttp:4.10.0` | Active (`RedirectApiClient.kt`) |
| **HTTP Logging** | `com.squareup.okhttp3:logging-interceptor:4.10.0` | Declared in `implementation` (`app/build.gradle.kts:118`), **unused** in source |
| **Serialization** | `org.jetbrains.kotlinx:kotlinx-serialization-json:1.8.0` + plugin | Active (`Models.kt`, `RedirectApiClient.kt`, `DynamicImporter.kt`, `TransferUtils.kt`, Nav routes) |
| **Concurrency** | `kotlinx-coroutines-core` & `-android:1.10.2` | Active (`StateFlow`, `SharedFlow`, `viewModelScope`, `Dispatchers.IO`/`Default`) |
| **Navigation** | `androidx.navigation:navigation-compose:2.8.9` | Active (type-safe `@Serializable` routes in `RedirectApp.kt:75-85`) |
| **Lifecycle / VM** | `lifecycle-runtime-ktx`, `-runtime-compose`, `-viewmodel-compose:2.8.7` | Active (`collectAsStateWithLifecycle`, `ViewModelProvider.Factory`) |
| **Local Storage** | `androidx.security:security-crypto:1.0.0` | Active (`SecurePreferences.kt`); Room/DataStore commented out (`app/build.gradle.kts:102,107-108`) |
| **QR Codes** | `com.google.zxing:core:3.5.3` | Active (`QrUtils.kt`) |
| **DI Framework** | None (manual construction in `MainActivity.kt:27-30` & `RedirectApp.kt:128-140`) | Manual wiring |
| **Testing** | JUnit `4.13.2`, Robolectric `4.16.1`, Compose UI Test, `kotlinx-coroutines-test:1.10.2`, AndroidX Test/Espresso | Active (`test/` and `androidTest/`) |

**Unused Gradle plugins & template artifacts observed:**
- `com.google.devtools.ksp` (`app/build.gradle.kts:7`), `com.google.android.libraries.mapsplatform.secrets-gradle-plugin` (`app/build.gradle.kts:8,76-80`), and `com.google.gms.google-services` (`app/build.gradle.kts:9,82`) are applied even though all KSP/Firebase/Retrofit/Room/Camera/Location dependencies are commented out (`app/build.gradle.kts:88-138`) and no `BuildConfig` secrets or Firebase APIs are referenced in app code.
- Leftover AI Studio scaffolding files exist in the repository root: `metadata.json` (declaring `MAJOR_CAPABILITY_SERVER_SIDE_GEMINI_API`, `metadata.json:5`), `.env.example` (commented `GEMINI_API_KEY`), and a `1.1 MB` `public/assets/aistudio/repomix-output_7e566c0a.xml`.

### Build Variants, ProGuard/R8, Linters & Tests
- **Build Types (`app/build.gradle.kts:44-58`):** `debug` and `release`. No product flavors (`N/A`).
- **Signing (`app/build.gradle.kts:28-42`):** `release` reads `KEYSTORE_PATH` (fallback `my-upload-key.jks`), `STORE_PASSWORD`, `KEY_PASSWORD`, alias `upload`; `debugConfig` points to `${rootDir}/debug.keystore` (`android`/`androiddebugkey`).
- **ProGuard / R8 (`app/build.gradle.kts:45-48`, `app/proguard-rules.pro:1-21`):**
  - `isMinifyEnabled = false` and `isCrunchPngs = false` in `release` (`app/build.gradle.kts:46-47`). `isShrinkResources` is not enabled.
  - `app/proguard-rules.pro` contains only unmodified template comments (no keep rules configured yet).
- **Linters & Formatters:** None configured (`N/A`). No `lint { ... }` block in `app/build.gradle.kts`, no Detekt, no ktlint/Spotless, and no CI workflows (`.github/` absent). `gradle.properties:15` sets `kotlin.code.style=official`.
- **Tests (`app/src/test` & `app/src/androidTest`):**
  - `ExampleUnitTest.kt` (373 LOC, **14** JVM unit tests): covers `ValidationUtils`, `ShareParser`, `StatsUtils`, `LinkPatch`, `DateUtils`, `CsvAndTimestampParser`, `DynamicImporter` (incl. v1 fast path), `TransferUtils`, and `RedirectApiClient.importLinksChunked` (501-item chunking via a fake OkHttp interceptor).
  - `ExampleRobolectricTest.kt` (350 LOC, 10 Robolectric/Compose UI tests on SDK 36): covers `strings.xml`, `QrUtils`, `AuthScreen`, `ShareScreen` IME behavior, `LinkRowCard` click targets, `SettingsScreen` principal banners, and `ImportLinksDialog` phone/tablet layouts.
  - `ExampleInstrumentedTest.kt` (22 LOC, 1 default template test verifying `BuildConfig.APPLICATION_ID == appContext.packageName`).

### Package Layout & LOC Distribution
Total files under `app/src`: **61 files** (incl. 2 `.ttf` fonts and image resources), **12,731 text lines**; **35 main Kotlin files totaling 11,694 LOC**.

| Directory / Component | Files | LOC | Primary Contents |
| :--- | ---: | ---: | :--- |
| `com.example` (`MainActivity.kt`) | 1 | 61 | Entry point, edge-to-edge, repo instantiation, `ACTION_SEND` handling |
| `com.example.data.network` | 1 | 468 | `RedirectApiClient.kt` (OkHttp client + all `/api/v1/*` calls + chunked import) |
| `com.example.data.repository` | 1 | 359 | `RedirectRepository.kt` (`SessionState`, `linksVersion`, auth/401/KV grace handling) |
| `com.example.data.storage` | 1 | 71 | `SecurePreferences.kt` (`EncryptedSharedPreferences` + plaintext fallback) |
| `com.example.domain.model` | 1 | 333 | `Models.kt` (all `@Serializable` DTOs, `LinkPatch`, enums) |
| `com.example.domain.util` | 8 | 1,665 | `DynamicImporter.kt` (838), `CsvAndTimestampParser.kt` (413), `ValidationUtils.kt` (151), `DateUtils.kt` (88), `StatsUtils.kt` (57), `ShareParser.kt` (48), `QrUtils.kt` (46), `TransferUtils.kt` (24) |
| `com.example.ui` (`RedirectApp.kt`) | 1 | 373 | Auth gating, `ViewModelProvider.Factory`, adaptive `NavigationBar`/`NavigationRail`, `NavHost` |
| `com.example.ui.components` | 6 | 1,735 | `LinkFormSheet.kt` (674), `LinkRowCard.kt` (367), `DailyChart.kt` (279), `QrCodeModal.kt` (201), `AccessExpiredBanner.kt` (122), `AppLogo.kt` (92) |
| `com.example.ui.screens.auth` | 1 | 521 | `AuthScreen.kt` (connection form, Zero Trust fields, KV bootstrap help) |
| `com.example.ui.screens.dashboard` | 2 | 924 | `DashboardScreen.kt` (568), `DashboardViewModel.kt` (356) |
| `com.example.ui.screens.settings` | 5 | 3,657 | `SettingsScreen.kt` (929), `SettingsViewModel.kt` (893), `ImportLinksDialog.kt` (893), `ImportMappingSection.kt` (681), `ImportResultsSection.kt` (261) |
| `com.example.ui.screens.share` | 2 | 607 | `ShareScreen.kt` (450), `ShareViewModel.kt` (157) |
| `com.example.ui.screens.stats` | 2 | 625 | `LinkStatsScreen.kt` (509), `LinkStatsViewModel.kt` (116) |
| `com.example.ui.theme` | 3 | 295 | `Theme.kt` (159), `Type.kt` (93), `Color.kt` (43) |
| `app/src/main/AndroidManifest.xml` | 1 | 44 | Permissions, `MainActivity`, `FileProvider` |
| `app/src/main/res` (XML) | 10 | 248 | `strings.xml` (150), backup/extraction/file_paths XML, drawables, themes/colors |
| `app/src/test` (JVM + Robolectric) | 2 | 723 | `ExampleUnitTest.kt` (373), `ExampleRobolectricTest.kt` (350) |
| `app/src/androidTest` | 1 | 22 | `ExampleInstrumentedTest.kt` (22) |

---

## 2. Current Behavior & Architecture Map

### End-to-End Application Flow
1. **Launch & Bootstrapping:**
   - `MainActivity.onCreate()` (`MainActivity.kt:23-43`) enables edge-to-edge, instantiates `SecurePreferences`, `RedirectApiClient`, and `RedirectRepository`, parses any incoming `ACTION_SEND` intent (`MainActivity.kt:32`), and mounts `RedirectApp`.
   - `RedirectApp` (`RedirectApp.kt:94-98`) collects `repository.session` and invokes `repository.bootstrapVerify()` inside `LaunchedEffect(Unit)`.
   - `RedirectRepository.bootstrapVerify()` (`RedirectRepository.kt:50-117`) loads `ServerConfig` from `SecurePreferences`. If `baseUrl` or `apiToken` is blank, it marks `isAuthenticated = false` and renders `AuthScreen`. Otherwise, it calls `GET /api/v1/auth/verify`:
     - **200 OK:** stores `Principal`, sets `isAuthenticated = true`.
     - **3xx or `<500` HTML response (`AccessSessionExpiredException`):** sets `isAuthenticated = true` and `accessExpired = true` so the user enters the app and sees `AccessExpiredBanner` pointing to Settings (`RedirectRepository.kt:77-84`).
     - **401 within 60s of `tokenSetAtMillis`:** keeps `isAuthenticated = true` with a Cloudflare KV eventual-consistency banner (`RedirectRepository.kt:86-94`).
     - **Any other `RedirectApiException` — including 401 outside the grace window, but also 429 and every 5xx:** clears stored `apiToken` (keeping `baseUrl` and Zero Trust headers) and returns to `AuthScreen` with `authError` (`RedirectRepository.kt:95-106`). *(See §3.1 [NEW] finding — this is a defect for non-401 statuses.)*
     - **Any other `Exception` (e.g., offline/DNS):** keeps `isAuthenticated = true` with `principal = null` (`RedirectRepository.kt:107-116`).
2. **Server Connection & Zero Trust (`AuthScreen.kt:93-521`, `RedirectRepository.kt:119-200`):**
   - Users enter Server Base URL, API Token, and optional `CF-Access-Client-Id` / `CF-Access-Client-Secret`. `connect()` normalizes/validates the URL, calls `GET /api/v1/auth/verify`, and persists `ServerConfig` on success.
   - An expandable first-time setup card offers a copyable Wrangler CLI command and a "Ping Server to Bootstrap" button calling unauthenticated `GET /api/v1/auth/verify` (`RedirectApiClient.kt:76-104`) to trigger Worker `initial_token` generation in KV (`redirect/apps/api/src/auth/middleware.ts:51-58`).
3. **Navigation Shell (`RedirectApp.kt:75-85, 125-372`):**
   - Authenticated UI uses Jetpack Navigation Compose with four `@Serializable` routes: `LinksRoute`, `ShareRoute`, `SettingsRoute`, and `StatsRoute(linkId)`.
   - Switches between bottom `NavigationBar` (`< 600.dp`) and `NavigationRail` (`>= 600.dp`, `RedirectApp.kt:175`). `StatsRoute` hides the top bar and bottom/rail chrome and renders its own `TopAppBar`.
   - `DashboardViewModel`, `ShareViewModel`, `SettingsViewModel` are created **outside** the `NavHost` (`RedirectApp.kt:142-144`) and are therefore scoped to the Activity's `ViewModelStore`; `LinkStatsViewModel` is scoped to its back-stack entry (`RedirectApp.kt:~350-357`).
4. **Short-Link CRUD, Search, Copy & QR (`DashboardScreen.kt`, `DashboardViewModel.kt`, `LinkFormSheet.kt`, `QrCodeModal.kt`):**
   - **List/Search/Filter/Sort/Pagination:** `GET /api/v1/links` with 400ms debounced search (`DashboardViewModel.kt:119-127`), status filter (`ALL`/`ACTIVE_ONLY`/`INACTIVE_ONLY`), 5 sort options, single active tag chip filter, pull-to-refresh, and Previous/Next offset pagination (`PAGE_SIZE = 20`).
   - **Quick Shorten & Full Form:** Quick-shorten posts `POST /api/v1/links` with only `targetUrl`, copies the resulting short URL, shows a snackbar with a `QR` action, and refreshes (`DashboardViewModel.kt:91-117`). `LinkFormSheet` supports create (`POST /api/v1/links`) and minimal-diff edit (`PATCH /api/v1/links/:id` via `LinkPatch.toJsonObject()`, sending only changed fields and explicit `null` for cleared `title`/`expiresAt`).
   - **Toggle & Delete:** Inline `Switch` patches `isActive`; overflow menu provides Stats, QR Code, Edit, and Delete (with confirmation dialog calling `DELETE /api/v1/links/:id`).
   - **QR Code Modal:** Generates a ZXing bitmap (`QrUtils.kt:16-35`), saves PNG via Storage Access Framework (`CreateDocument("image/png")`), or writes PNG to `cacheDir/qr/` and shares via `FileProvider` (`QrCodeModal.kt:66-87, 156-173`).
5. **Incoming Android Share Target (`MainActivity.kt:45-60`, `ShareParser.kt`, `ShareScreen.kt`, `ShareViewModel.kt`):**
   - `MainActivity` registers an `ACTION_SEND` (`text/plain`) intent filter (`AndroidManifest.xml:26-30`) with `launchMode="singleTask"`.
   - `ShareParser.extractSharedPayload()` extracts the first `http(s)://` URL, strips trailing punctuation, and derives a title from remaining text or `EXTRA_SUBJECT`.
   - `RedirectApp` forwards `pendingShare` to `ShareViewModel.applyIncomingShare()`, switches to `ShareRoute`, and runs a duplicate check (`GET /api/v1/links?targetUrl=...&limit=1`, exact match on `target_url`, `redirect/apps/api/src/db/links.ts:119-121`).
   - Incoming URL deep links / Android App Links (`ACTION_VIEW`): **`N/A`** (none declared in `AndroidManifest.xml`).
6. **Per-Link Analytics (`LinkStatsScreen.kt`, `LinkStatsViewModel.kt`, `DailyChart.kt`):**
   - Fetches `GET /api/v1/links/:id/stats?days={7|30|90|365}`, zero-fills missing UTC days (`StatsUtils.zeroFillDailySeries`), computes period totals and peak day, renders a 2×2 KPI grid, interactive touch/drag `DailyChart` (bar mode `<=30` days, line/area mode `>30` days), and optional Top Countries / Top Referrers breakdowns. Also supports in-place Edit and QR modal.
7. **Token Lifecycle & Import/Export (`SettingsScreen.kt`, `SettingsViewModel.kt`, `ImportLinksDialog.kt`):**
   - **Session & Tokens:** Shows masked stored token with reveal/copy, Zero Trust editor dialog, Sign Out, and (for `env`/`initial` principals, matching backend `requireTokenAdmin`, `redirect/apps/api/src/routes/tokens.ts:18-32`) token listing (`GET /api/v1/tokens`), creation with `Never/7d/30d/90d` expiry (`POST /api/v1/tokens`), initial token rotation with automatic local token update (`POST /api/v1/tokens/initial/rotate`), single revocation (`DELETE /api/v1/tokens/:id`, hidden for the protected `initial` row), and bulk custom revocation (`DELETE /api/v1/tokens`).
   - **Export:** Cursor-paginated `GET /api/v1/links/export` (500/page, capped at 200 pages), serialized to pretty-printed JSON (`TransferUtils.buildExportJson`) and saved via `CreateDocument("application/json")`.
   - **Import:** Reads a JSON/CSV file via `OpenDocument`, supports Redirect v1 fast-path or dynamic JSON array discovery / CSV delimiter+header parsing, auto-maps column aliases, validates/coerces rows client-side (`DynamicImporter`, `CsvAndTimestampParser`), uploads in 200-link chunks (`POST /api/v1/links/import`) with cancel/partial-retry support, and merges client + server row reports. `slug` is optional per row; the Worker auto-generates one when omitted (`redirect/packages/shared/src/schemas.ts:221-222`, `DynamicImporter.kt:28`).
8. **Local Persistence / Caching & Offline Behavior:**
   - **Local database / Room / link cache:** **`N/A`** — no SQLite/Room database or offline link cache exists; all link/stats/token reads hit the Worker API directly.
   - **Persisted local state:** Only `ServerConfig` (`baseUrl`, `apiToken`, `tokenSetAtMillis`, `cfAccessClientId`, `cfAccessClientSecret`) via `SecurePreferences`.
   - **Offline behavior:** No connectivity monitor or offline queue. Launch-time network errors keep `isAuthenticated = true` (`principal = null`) so screens can display per-screen error/retry banners; mutations fail directly with OkHttp `IOException` messages.

### Layering & Separation of Concerns
The project defines `data/`, `domain/`, and `ui/` packages, but responsibilities are partially mixed in practice:
- **Good separation in `domain/util/`:** Validation, CSV/timestamp parsing, dynamic import transformation, stats zero-filling, and share parsing are pure Kotlin objects with no Android UI dependency (except `QrUtils`, which depends on `android.graphics.Bitmap`, `Context`, and `FileProvider` inside `domain/util/QrUtils.kt:3-7`).
- **Mixed boundaries in `ui/` and `data/`:**
  - `MainActivity` acts as a manual service locator, recreating the entire data graph in `onCreate` (`MainActivity.kt:27-30`) — the root cause of the §3.1 Critical finding.
  - `AuthScreen` has no ViewModel and invokes `repository.connect()`, `repository.pingForInitialToken()`, and `repository.dismissAccessBanner()` directly from a composable coroutine scope (`AuthScreen.kt:95, 146-148, 189, 482`).
  - `SettingsScreen` takes both `SettingsViewModel` **and** `RedirectRepository` directly (`SettingsScreen.kt:86-88`), calling `repository.logout()` (`line 267`) and `repository.updateZeroTrustHeaders()` (`line 822`) directly from the UI while delegating token/import/export calls to `SettingsViewModel`.
  - `SettingsViewModel` mixes two unrelated concerns: API token management and a ~550-line JSON/CSV import state machine (`SettingsViewModel.kt:348-892`).
  - `RedirectApiClient` mixes low-level HTTP transport (`executeJson`) with higher-level client orchestration (`exportAllLinks` pagination loop, `importLinksChunked` batching & partial-error aggregation, `RedirectApiClient.kt:245-366`).
  - `domain/model/Models.kt` couples domain data models directly to wire-format `@Serializable` annotations and manual JSON serialization (`LinkPatch.toJsonObject()`, `Models.kt:101-119`). This is acceptable for a client of this size; no action recommended.

---

## 3. Neutral Evaluation Lenses

Severity scale: **Critical** = deterministic corruption of app/session state in normal use; **High** = data loss, credential loss, or security exposure under realistic conditions; **Medium** = user-visible incorrect behavior or meaningful risk; **Low** = edge case, polish, or maintainability.

### 3.1 Android Lifecycle, Compose State & Network Resilience

**What works well**
- State collection uses `collectAsStateWithLifecycle()` consistently across `RedirectApp.kt:94`, `DashboardScreen.kt:87`, `ShareScreen.kt:88`, `LinkStatsScreen.kt:78`, and `SettingsScreen.kt:92`.
- `DashboardViewModel` propagates mutations from other screens (Share, Stats edit, Import) via `repository.linksVersion` (`RedirectRepository.kt:299-312, 351`; `DashboardViewModel.kt:66-74`).
- `SettingsViewModel` preserves partial progress and computes remaining retry slices when a chunked import fails or is cancelled mid-batch (`SettingsViewModel.kt:814-853`) — but see the §3.2 [NEW] finding on in-flight chunk double-submission.
- `RedirectRepository` explicitly models Cloudflare KV eventual consistency (60s grace window on 401 after token save/rotation) and Cloudflare Access interception (`RedirectRepository.kt:77-95, 258-281`).

**Observed gaps or risks**
- **[Critical] Repository split-brain on configuration change (`MainActivity.kt:27-30`, `RedirectApp.kt:96-98, 128-144`):** `MainActivity.onCreate()` constructs a brand-new `RedirectRepository` (and `RedirectApiClient`/`OkHttpClient`) on every Activity recreation (rotation, dark-mode toggle, locale change). `RedirectApp` re-runs `repository.bootstrapVerify()` against the new instance (whose initial `SessionState.isBootstrapping = true` flashes a full-screen spinner and issues a `/auth/verify` request on every rotation) and collects the **new** `repository.session`. Meanwhile `viewModel(factory = vmFactory)` (`RedirectApp.kt:142-144`) returns the **surviving** Activity-scoped `DashboardViewModel`, `ShareViewModel`, and `SettingsViewModel`, which still hold the **first** repository. From then on: 401 auto-logout, Access-expired banners, and initial-token rotation performed through those ViewModels update a repository that `RedirectApp` no longer observes; and `LinkStatsViewModel` (created with the *new* repository, `RedirectApp.kt:~357`) bumps a `linksVersion` that `DashboardViewModel` never sees. The old repository also pins its `OkHttpClient` (the leak is bounded to that one extra client, not one per rotation). **Fix direction:** hoist the data graph to `Application` scope (or a retained holder) so exactly one repository exists per process.
- **[NEW][High] Transient server errors at launch permanently delete the stored API token (`RedirectRepository.kt:95-106`):** `bootstrapVerify()` treats *every* non-grace `RedirectApiException` as invalid credentials. `executeJson` raises `RedirectApiException` for any non-2xx, non-HTML(<500) response (`RedirectApiClient.kt:403-426`), so an HTTP **429** from the Worker's per-IP API rate limiter (`redirect/apps/api/src/auth/middleware.ts:7-17, 37-38`), a Worker **500**, or a Cloudflare **502/503/520-series** page (HTML 5xx is deliberately excluded from the Access check at `RedirectApiClient.kt:400`) all reach `prefs.clearTokenKeepUrl()`. The user is signed out and must re-paste a token that, for `initial_token`, is only retrievable from the Cloudflare dashboard. `runAuthenticated()` correctly limits sign-out to `status == 401` (`RedirectRepository.kt:262`); `bootstrapVerify()` should match it and treat other statuses like the offline path.
- **[Medium] Stale cross-session data retained in Activity-scoped ViewModels after sign-out (`RedirectApp.kt:112-144`, `DashboardViewModel.kt:77-81`, `SettingsViewModel.kt:132-142`):** When `logout()` (or a 401) sets `isAuthenticated = false`, `RedirectApp` switches to `AuthScreen` without clearing the Activity `ViewModelStore`. On re-login in the same process, `DashboardViewModel.loadInitialIfNeeded()` skips fetching because `isLoading` is already `false`, so the previous server's links remain until manual refresh; `ShareViewModel` and `SettingsViewModel` retain `createdLink`, `tokens`, `importState`, etc.
  - **[NEW] Related:** `SettingsViewModel.loadTokensIfNeeded(false)` sets `isLoadingTokens = false` (`SettingsViewModel.kt:133-137`). If `canManageTokens` later becomes `true` (sign-in with a different principal kind, or `principal` arriving after an offline launch), the guard at `line 139` (`tokens.isEmpty() && isLoadingTokens`) is false and the token list is **never fetched** until the user taps Refresh.
  - Fix together with the Critical item by scoping these ViewModels to the authenticated session (e.g., a nested nav graph / keyed `ViewModelStoreOwner` cleared on sign-out).
- **[Medium] `CancellationException` swallowed by broad `catch (e: Exception)` (`RedirectRepository.kt:107-116, 171-179, 215-217`, `SettingsViewModel.kt:337-345`):** The pattern is pervasive, but it only has user-visible effects where work runs in a composition-scoped `rememberCoroutineScope()`:
  - **Export** (`SettingsScreen.kt:104-124`): switching tabs or rotating mid-export cancels the scope; `buildExportJsonString()` catches the cancellation and writes `"StandaloneCoroutine was cancelled"` into `exportStatusMessage`, which persists in the Activity-scoped ViewModel and is rendered at `SettingsScreen.kt:590-592`.
  - **Connect** (`AuthScreen.kt:145-149`): a cancelled `connect()` writes the cancellation message into `authError`. Today this is masked by the split-brain (the old repository is discarded); it becomes visible once the Critical item is fixed.
  - ViewModel catch sites (`DashboardViewModel.kt`, `ShareViewModel.kt`, `LinkStatsViewModel.kt`) only see cancellation in `onCleared()`, so their impact is nil; rethrowing there is hygiene, not a bug fix.
- **[Medium] Duplicate concurrent list fetches & out-of-order response races (`DashboardViewModel.kt:66-74, 103-107, 240-251, 303-306, 314-355`, `LinkStatsViewModel.kt:88-115`):**
  - Every repository mutation (`createLink`, `patchLink`, `deleteLink`, import) increments `linksVersion`, which triggers `fetchLinks()` from `init`; `quickShorten()`, `createFromForm()`, and `confirmDelete()` *also* call `fetchLinks()` explicitly — two concurrent `GET /api/v1/links` per mutation. `toggleLinkActive()`/`patchFromForm()` patch the row locally *and* trigger a full refetch via `linksVersion`.
  - Neither `DashboardViewModel.fetchLinks()` nor `LinkStatsViewModel.loadStats()` cancels the previous `Job`, so a slower earlier response (e.g., `365d` → `7d`, or rapid filter changes) can overwrite newer state.
- **[Medium] Incoming `ACTION_SEND` intent re-processed on recreation (`MainActivity.kt:32, 51-60`):** `handleShareIntent(intent)` runs unconditionally in `onCreate()`, including when `savedInstanceState != null` and when relaunched from Recents. Rotating after sharing re-navigates to `ShareRoute` and `applyIncomingShare()` resets `ShareUiState` (`ShareViewModel.kt:47-57`), discarding edits and the "created" result.
- **[Medium] Stats screen hides refresh/period errors behind stale data (`LinkStatsScreen.kt:121-152`, `LinkStatsViewModel.kt:199-203`):** `isLoading` and `error` are rendered only when `stats == null`. After the first load, changing period shows no progress indicator, and if the request fails the **previous period's chart and KPIs stay on screen under the newly selected period chip** with no error shown.
- **[Medium] Offline launch hides token management until the next bootstrap (`RedirectRepository.kt:107-116`, `SettingsScreen.kt:128-134`):** When offline at launch, `principal = null`, so `canManageTokens = false` and Settings shows "Token Management Restricted". Nothing re-verifies `principal` when connectivity returns. (Today any Activity recreation re-bootstraps as a side effect of the Critical bug; after that fix, only sign-out/in or process restart would recover.)
- **[Low] Lost one-shot events (`DashboardViewModel.kt:60`, `ShareViewModel.kt:42`, `DashboardScreen.kt:99-117`, `ShareScreen.kt:117-124`):** *(Mechanism corrected — see §5.)* `MutableSharedFlow()` with no replay/buffer **drops** an emission when there is no subscriber; it does not suspend indefinitely. If the screen isn't collecting when `createLink` returns (tab switch, rotation), the `LinkShortenedAndCopied`/`CreatedAndCopied` event is lost and the short URL is **never copied to the clipboard** despite the flow being named "…AndCopied". Secondary effect: the collector suspends inside `showSnackbar(duration = Long)` (~10s), so a second `emit` (e.g., delete right after quick-shorten) waits for the first snackbar before the explicit `fetchLinks()` runs.
- **[Low] Unsaved form state lost on configuration change (`AuthScreen.kt:103-117`, `LinkFormSheet.kt:104-120`, `SettingsScreen.kt:786-791, 867-868`):** Form inputs use `remember` rather than `rememberSaveable` (or ViewModel state).
- **[Low] Deleting the last link on page > 1 strands the user on an empty page (`DashboardViewModel.kt:298-311`):** `confirmDelete()` re-fetches with the existing `offset` rather than stepping back when the page empties.

---

### 3.2 API Contract & Data Handling

*Verified against read-only inspection of `redirect/apps/api/src/routes/{links,tokens,stats}.ts`, `redirect/apps/api/src/auth/{middleware,tokens}.ts`, `redirect/apps/api/src/{errors,index}.ts`, `redirect/apps/api/src/db/links.ts`, `redirect/packages/shared/src/{constants,schemas}.ts`.*

**What works well**
- **Strong endpoint & payload parity:** All **13** active endpoints (`GET /auth/verify`; `/links` GET/POST; `/links/:id` PATCH/DELETE; `/links/:id/stats`; `/links/export`; `/links/import`; `/tokens` GET/POST/DELETE; `DELETE /tokens/:id`; `POST /tokens/initial/rotate`) match HTTP verbs, paths, query parameter names, and JSON field names in the Worker (`RedirectApiClient.kt:76-366` vs. `redirect/apps/api/src/routes/*.ts`). `stats?days` uses the backend's accepted range (1–365, `schemas.ts:139-141`).
- **Accurate `PATCH` null-clearing semantics:** `LinkPatch.toJsonObject()` (`Models.kt:101-119`) emits only modified keys and serializes explicit `JsonNull` for cleared `title`/`expiresAt`, matching `updateLinkSchema`'s non-empty refine and null-clearing contract (`redirect/packages/shared/src/schemas.ts:110-123`) and the backend's reliance on clients not resending an untouched past expiry (`redirect/apps/api/src/routes/links.ts:207-214`).
- **Safe JSON deserialization settings:** `Json { ignoreUnknownKeys = true; explicitNulls = false }` (`RedirectApiClient.kt:70-73`) safely ignores extra backend fields such as `brandingExternalLinks` on `/api/v1/auth/verify` (`redirect/apps/api/src/routes/tokens.ts:40`).
- **Validation constants mirror `@redirect/shared`:** `RESERVED_SLUGS`, `SLUG_REGEX`, `REDIRECT_STATUS_CODES`, `MAX_URL_LENGTH` (2048), `MAX_TAGS` (10), `MAX_TAG_LENGTH` (32), `MAX_TITLE_LENGTH` (200), `EXPORT_DEFAULT_LIMIT` (500), and `IMPORT_CHUNK_SIZE` (200 = `IMPORT_CLIENT_CHUNK_SIZE`) match `redirect/packages/shared/src/constants.ts:1-23`. Token-admin gating (`env`/`initial`) matches `requireTokenAdmin`.
- **`429 Retry-After` and error envelope parsing:** `RedirectApiClient.kt:404-426` parses `{ error: { code, message, details } }` (`redirect/apps/api/src/errors.ts:20-35`) and surfaces `Retry-After` on HTTP 429 (`redirect/apps/api/src/auth/middleware.ts:14`, always `"60"`).

**Observed gaps or risks**
- **[NEW][High] Cancel/timeout → Retry re-submits a chunk the server already processed (`RedirectApiClient.kt:291-347, 394`, `SettingsViewModel.kt:749-751, 814-853`):** `executeJson` runs a blocking `execute()` inside `withContext(Dispatchers.IO)`. When the user presses **Cancel** mid-chunk, the HTTP call is not aborted; the Worker commits the chunk, but `withContext`'s prompt-cancellation guarantee discards the response and throws `CancellationException`. `importLinksChunked` reports `processedCount = offset` (excluding that chunk), and `remainingRetryItems = itemsToSubmit.drop(processedValid)` re-queues it. The same occurs on a read timeout (30s) after the server committed. On **Retry**:
  - rows **without a slug** (optional in `importLinkItemSchema`, `redirect/packages/shared/src/schemas.ts:221-222`; auto-generated server-side) are **created a second time as duplicate links** with new random slugs;
  - rows with slugs under `skip` are reported as *skipped* instead of *created*; under `overwrite` they are re-applied (idempotent but miscounted as *updated*).
  Wiring `call.cancel()` via `suspendCancellableCoroutine` (the original audit's suggestion) reduces wasted work but **does not fix this**, because the server may already have committed. The UI must treat the in-flight chunk as "unknown outcome" (e.g., warn before retrying slug-less rows, or assign client-side slugs before upload so retries are idempotent under `skip`).
- **[Medium] `ImportChunkException` bypasses `runAuthenticated` 401/Access handling (`RedirectApiClient.kt:318-346`, `RedirectRepository.kt:250-283, 345-353`):** `importLinksChunked()` wraps every exception — including `AccessSessionExpiredException` and `RedirectApiException(401)` — in `ImportChunkException`, which `runAuthenticated()` does not inspect. Access expiry or token revocation mid-import shows only the import error text; the Access banner / sign-out / KV-grace flow does not run until the next non-import request. (Check `e.causeException` in `runAuthenticated` or rethrow auth exceptions unwrapped.)
- **[Low] Silent export truncation at 200 pages (`RedirectApiClient.kt:252-270`):** `exportAllLinks()` stops after 200 × 500 = 100,000 links even if `pagination.hasMore` is still `true`, writing a truncated file with no warning. Unlikely at personal-shortener scale; a one-line warning or error suffices.
- **[Low] Missing client-side `MAX_SEARCH_LENGTH` (200) guard (`DashboardScreen.kt:215-218`, `DashboardViewModel.kt:119-133`):** Backend `listLinksQuerySchema` enforces `search: z.string().max(200)` (`redirect/packages/shared/src/schemas.ts:127`). Pasting >200 characters yields a 400 `validation_error` banner. Clamp input to 200.
- **[Low] CSV timestamp parsing edge cases (`CsvAndTimestampParser.kt:38-39, 371-381`):**
  - `SLASH_DATETIME_REGEX` captures an optional `GMT|UTC|[+-]HH:?MM` suffix (group 10), but the match handler never reads group 10, so `[+-]HH:MM` offsets are silently ignored and the wall-clock time is treated as UTC (`GMT`/`UTC` suffixes are unaffected).
  - **[NEW]** The `(\d{1,2})/(\d{1,2})/(\d{4})` branch always maps group 4 → month and group 5 → day (US `M/D/YYYY`). Day-first (`DD/MM/YYYY`) exports are silently mis-parsed when both parts are ≤ 12 (otherwise rejected as invalid). Mitigated by the import preview.
- **[Low] Wrangler bootstrap command hardcodes `--local` (`AuthScreen.kt:81-82`):** `WRANGLER_KV_CMD` uses `--local`, which `redirect/README.md:86` documents only for local `pnpm dev`; for a deployed Worker the README directs users to the Cloudflare Dashboard KV view (`redirect/README.md:84`) — the command shown in-app returns nothing for production users.
- **[Low] Raw JSON error details exposed in UI & HTML error misattribution (`RedirectApiClient.kt:400-413`):**
  - Zod `details` arrays are stringified directly into error banners (truncated at 220 chars, `line 410-412`).
  - Any `<500` `text/html` response throws `AccessSessionExpiredException`. The Worker returns JSON for all `/api/*` paths (`redirect/apps/api/src/index.ts:49-50, 62-66`), so this only misfires for a wrong host or a base URL with an extra path segment (e.g., `https://host/app`), where the user is told Cloudflare Access is at fault.

---

### 3.3 Performance & Resource Handling

**What works well**
- `LazyColumn` uses stable keys (`key = { it.id }` in `DashboardScreen.kt:463`, keyed section items in `SettingsScreen.kt` and `LinkStatsScreen.kt`).
- `SettingsViewModel.loadImportFile()` offloads files `>= 50,000` characters to `Dispatchers.Default` (`SettingsViewModel.kt:375, 389`) and debounces constant-value edits when `rawRows.size > 50` (`SettingsViewModel.kt:652, 691-695`).
- High-resolution QR bitmaps generated for saving/sharing (1024×1024) run on `Dispatchers.IO` (`QrCodeModal.kt:71-78, 159-164`).
- `RedirectApiClient` sets explicit OkHttp timeouts (15s connect, 30s read/write, `RedirectApiClient.kt:463-465`).

**Observed gaps or risks**
- **[Medium] Synchronous main-thread import re-transforms (`SettingsViewModel.kt:520, 545, 568, 636, 645, 665`):** `toggleCustomizeV1Mapping()`, `selectJsonArrayPath()`, `updateCsvOptions()` (re-parses the whole CSV), and `updateFieldMode()`/`updateSourceField()` (via `applyUpdatedMapping(debounce = false)`) run `DynamicImporter.transformMappedRows()` on the main thread regardless of row count, even though the initial load of the same file was offloaded. Multi-thousand-row files will jank/ANR on each mapping change.
- **[Medium] Unbounded in-memory file loading during Import (`ImportLinksDialog.kt:121-123`, `SettingsViewModel.kt:53, 63, 66`):** `openInputStream(uri).bufferedReader().readText()` reads arbitrarily large files fully into memory. For CSV imports, `ImportDialogState` simultaneously retains `rawContent`, `rawRows`, and `transformedResult`. A simple size cap (see §4 Q9) is sufficient; streaming is likely unnecessary.
- **[Medium] Release build ships without R8 / resource shrinking (`app/build.gradle.kts:45-52, 96`):** *(Moved from §3.4; reframed as size, not security.)* `isMinifyEnabled = false` ships the full `material-icons-extended` library (thousands of icon classes), unused `logging-interceptor`, and all of OkHttp/serialization unshrunk. Enabling R8 needs a quick check of kotlinx-serialization / type-safe Navigation route keep rules (the serialization plugin ships consumer rules).
- **[Low] Other main-thread work:**
  - `SecurePreferences` initializes Android Keystore + `EncryptedSharedPreferences` on the main thread in `MainActivity.onCreate()` (`MainActivity.kt:28`, `SecurePreferences.kt:10`) — currently repeated on every rotation because of the Critical item.
  - `buildExportJsonString()` runs `TransferUtils.buildExportJson()` (pretty-printing all links) on the caller's `Main` dispatcher (`SettingsViewModel.kt:329`, `SettingsScreen.kt:105-106`).
  - `QrCodeModal.kt:62-64` generates the 512×512 preview synchronously in composition (a few ms; move to `produceState`/IO only if profiling shows jank).

---

### 3.4 Security, Privacy & Platform Compliance

**What works well**
- **No sensitive logging:** Zero `android.util.Log`, `println`, `printStackTrace`, or `HttpLoggingInterceptor` usages exist anywhere in `app/src/main` (verified by full codebase search).
- **Redirects disabled on `OkHttpClient` (`RedirectApiClient.kt:461-462`):** `followRedirects(false)` and `followSslRedirects(false)` prevent `Authorization: Bearer ...` and `CF-Access-Client-Secret` headers from being leaked to third-party domains on unexpected redirects.
- **Least-privilege permissions & safe `FileProvider`:** Only `android.permission.INTERNET` is requested (`AndroidManifest.xml:4`). `FileProvider` is `android:exported="false"` with `grantUriPermissions="true"` restricted strictly to `cache-path` `qr/` (`AndroidManifest.xml:33-41`, `res/xml/file_paths.xml:3`), and `QrUtils.kt:39` sanitizes slugs before building cache filenames.
- **Loop prevention & unsafe URL character rejection:** `ValidationUtils.validateTargetUrl()` (`ValidationUtils.kt:68-100`) rejects non-`http(s)` schemes (e.g., `javascript:`, `file:`, `intent:`), control characters, unencoded spaces, and URLs pointing to the Redirect server's own host.
- **`android:allowBackup="false"` set (`AndroidManifest.xml:7`):** Disables Auto Backup on API < 31 and cloud backup on API 31+.
- **No WebView (`N/A`):** No `WebView` or JavaScript bridge exists in the app.

**Observed gaps or risks**
- **[High] Silent fallback to unencrypted `SharedPreferences` on Keystore/Tink failure (`SecurePreferences.kt:12-26`):** `createPrefs()` catches every `Exception` from `MasterKeys.getOrCreate` / `EncryptedSharedPreferences.create` and silently switches to plaintext `redirect_fallback_prefs`; the comment shows this was meant only for JVM tests. Realistic production triggers are a corrupted/undecryptable Tink keyset (notably after a device-to-device transfer, see next item) and OEM Keystore bugs. After fallback the user is effectively signed out, and the next sign-in writes `apiToken` and `cfAccessClientSecret` to plaintext XML — permanently, with no indication. (Storage is still app-private, hence High rather than Critical.) `androidx.security:security-crypto` is deprecated upstream, with `MasterKeys` deprecated earlier still (`gradle/libs.versions.toml:44`). *(The original claim that a lock-screen credential change triggers this was removed: `MasterKeys.AES256_GCM_SPEC` keys are not user-authentication-bound.)*
- **[Medium] Incomplete Android 12+ `data_extraction_rules.xml` (`AndroidManifest.xml:8-9`, `res/xml/data_extraction_rules.xml:6-19`):** On API 31+, `android:allowBackup="false"` does **not** disable device-to-device transfer, and `<device-transfer>` is commented out, so D2D copies all shared prefs. The encrypted prefs arrive without their Keystore key, which drives the plaintext fallback above; any existing `redirect_fallback_prefs.xml` is copied as plaintext. Add `<device-transfer>` excludes for `sharedpref` (and mirror them in `backup_rules.xml`).
- **[Medium] Cleartext HTTP accepted by the URL validator (`AndroidManifest.xml:6-14`, `ValidationUtils.kt:40-56`):** `validateServerBaseUrl()` accepts an explicit `http://` URL (bare hosts default to `https://`, `ValidationUtils.kt:29-35`). No `networkSecurityConfig` / `usesCleartextTraffic` is declared, so on Android 7.0–8.1 (API 24–27) devices cleartext is permitted and the bearer token and `CF-Access-Client-Secret` travel unencrypted; on API 28+ the request fails at runtime with an opaque OkHttp cleartext error. Requires the user to type `http://`, hence Medium. Resolve per §4 Q3 (e.g., HTTPS-only in release with a debug-only exception for `10.0.2.2`/`localhost`).
- **[Medium] Sensitive API tokens copied to clipboard without `EXTRA_IS_SENSITIVE` (`SettingsScreen.kt:250-253, 651-654`):** Copying the stored token or a newly created/rotated token uses `LocalClipboardManager.setText(...)`, which does not set `ClipDescription.EXTRA_IS_SENSITIVE`. On Android 13+ the system clipboard overlay shows the token in plaintext, and keyboard clipboard managers (e.g., Gboard) retain it in their history; both honor the sensitive flag. Use `ClipboardManager` with a `ClipData` carrying the extra (or `ClipEntry` on Compose ≥ 1.8).
- **[Low] Placeholder `namespace` and AI Studio `applicationId` (`app/build.gradle.kts:13, 17`):** `namespace = "com.example"` and `applicationId = "com.aistudio.redirect.v7k2m"` are unsuitable for long-term release identity (`applicationId` cannot change after publication without a new listing — see §4 Q1).
- **[Low] Uncaught exceptions on ContentResolver / file I/O (`ImportLinksDialog.kt:111-127`, `QrCodeModal.kt:158-164`):** `ImportLinksDialog` does not wrap `contentResolver.query` / `openInputStream` (`SecurityException`, `FileNotFoundException` on revoked/cloud URIs) and `QrCodeModal`'s share path does not catch `IOException` from `writeQrPngToCache` (e.g., disk full); both run in `scope.launch` with no handler and will crash the app. *(The original claim about `ShareScreen.kt:220-224` / `ActivityNotFoundException` was removed: `Intent.createChooser` always resolves.)*

---

### 3.5 Code Quality & Maintainability

**What works well**
- Domain utilities (`ValidationUtils`, `ShareParser`, `StatsUtils`, `CsvAndTimestampParser`, `DynamicImporter`) are clean, deterministic, well-factored, and already covered by fast JVM unit tests (`ExampleUnitTest.kt`).
- Compose UI components consistently include `testTag(...)` modifiers, enabling reliable Robolectric/Compose UI testing (`ExampleRobolectricTest.kt`).
- Adaptive layout support (`NavigationBar` vs. `NavigationRail`, single-pane vs. two-pane `ImportLinksDialog`) is thoughtfully implemented with Material 3 tokens and semantic color composition locals (`Theme.kt:20-66`).

**Observed gaps or risks**
- **[Medium] No tests on stateful core layers (`ExampleUnitTest.kt`, `ExampleRobolectricTest.kt`):** Zero tests exist for `RedirectRepository` (bootstrap branches, 401 auto-logout, KV grace window, Access interception, token rotation), any ViewModel, `SecurePreferences`, `MainActivity` intent handling, or `RedirectApiClient` error mapping / export pagination (only the `importLinksChunked` happy path is tested). Every High/Critical defect in this report sits in that untested code; a fake-interceptor `RedirectRepository` test suite would have caught the token-wipe and import-retry bugs.
- **[Low] Oversized files & mixed responsibilities:** `SettingsScreen.kt` (929), `SettingsViewModel.kt` (893), `ImportLinksDialog.kt` (893), `DynamicImporter.kt` (838), `ImportMappingSection.kt` (681), and `LinkFormSheet.kt` (674) are ~42% of main Kotlin LOC. Splitting `SettingsViewModel` into token-management and import ViewModels, and giving `AuthScreen` a ViewModel (instead of calling the repository from composables, `AuthScreen.kt:95`, `SettingsScreen.kt:88`), would make the §3.1 fixes testable. Not a defect on its own.
- **[Low] Duplicated keyboard bring-into-view logic (`AuthScreen.kt:120-143`, `LinkFormSheet.kt:122-144`, `ShareScreen.kt:95-115`):** Near-identical `BringIntoViewRequester` + `onSizeChanged` + double-`withFrameNanos` blocks in three screens; extract a shared modifier/helper.
- **[Low] Hardcoded strings & unused resources:** Many visible strings in Settings/Import/Form/Chart/Banner composables are literals. Unused: strings `form_no_changes`, `links_copied_toast`, `auth_kv_grace_warning`, `import_summary_{created,updated,skipped,failed}`, and every color in `res/values/colors.xml` (template `purple_*`/`teal_*`/`black`/`white`). Localization priority depends on §4 Q8.
- **[Low] Dead code & unused build config:**
  - Dead code: `RedirectApiClient.getLink()` (`RedirectApiClient.kt:158-165`, no callers), `ValidationUtils.MIN_TOKEN_EXPIRY_LEAD_MS` (`ValidationUtils.kt:20`, unused; mirrors the backend's 2-minute rule, `redirect/apps/api/src/routes/tokens.ts:128`).
  - Unused build dependencies/plugins: `logging-interceptor`, `ksp`, `secrets`, `google-services`, 20+ commented-out catalog entries (`app/build.gradle.kts:88-138`), and the 1.1 MB `public/assets/aistudio/repomix-output_7e566c0a.xml`. Removal is gated on §4 Q1 (AI Studio compatibility).
  - Deprecated APIs: `MasterKeys` / `EncryptedSharedPreferences` (`SecurePreferences.kt:5-6`; addressed by the §3.4 High item).
- **[Low] Chart hit-testing misaligned with bar slots (`DailyChart.kt:112, 124, 164-169`):** Bars occupy equal `w / count` slots, but tap/drag uses `round((x / w) * (count - 1))`. On the 7-day chart, the outer ~42% of the first and last bars' slots select the neighbouring bar. Use `floor(x / slotWidth)` in bar mode.

---

## 4. Unknowns & Questions for the Owner

The following product decisions and constraints cannot be verified from the codebase alone and should be clarified before structural refactoring:

1. **Distribution & Package Identity:** Is this app already published (or planned for Play Store / F-Droid / GitHub Releases)? Changing `applicationId` (`com.aistudio.redirect.v7k2m`) breaks in-place upgrades for existing installs, and AI Studio comments in `app/build.gradle.kts:26-27, 49-55` warn against modifying `signingConfigs`—is AI Studio build compatibility still required? Answer: Not published. Will be released independently. Backward compability is not required. Use application ID = me.azraftaohid.redirect.
2. **Minimum Supported Android Version:** Is `minSdk = 24` (Android 7.0) a firm requirement, or can it be raised to `minSdk = 26` (Android 8.0, unlocking `java.time` without desugaring) or `minSdk = 28` (Android 9+, native cleartext-blocked default)? Answer: use minSdk = 28.
3. **Cleartext `http://` Support:** Should release builds strictly enforce HTTPS-only (`https://`) server URLs and permit `http://` (e.g., `10.0.2.2`, `localhost`, Tailscale/LAN IPs) **only** in `debug` builds, or do self-hosters legitimately connect to plain `http://` LAN instances in release builds? Answer: permit `http://` URLs in release builds.
4. **Single-Server vs. Multi-Server Profiles:** Today the app stores one `ServerConfig`. Is multi-server/profile switching planned, or is single active server permanently the target scope? Answer: Multi-server may be added in future release. Single server for now.
5. **Zero Trust Credential Lifecycle on Sign-Out:** `clearTokenKeepUrl()` (`SecurePreferences.kt:55-60`) removes only `apiToken`, so `CF-Access-Client-Id`/`Secret` persist and pre-fill `AuthScreen` after "Lock / Sign Out". Is that the intended convenience (personal devices), or should Sign Out wipe them too (shared devices)? *(Moved here from §3.4: this is a product decision, not a defect.)* Answer: clear `CF-Access-Client-Id`/`Secret` too.
6. **Offline & Local Caching Expectations:** Is online-only operation (no Room cache, explicit offline error/retry states) sufficient for v1+, or is offline read caching / queued link creation desired? Answer: Online-only is sufficient for now.
7. **Share Sheet & Deep Link Scope:** Currently `ACTION_SEND` (`text/plain`) opens inside the main app (`singleTask`). Should sharing from a browser stay inside the full app or open a lightweight bottom-sheet/overlay activity that returns immediately to the calling app? Are incoming `ACTION_VIEW` deep links (e.g., opening short links or `redirect://` URIs) out of scope? Answer: Lightweight bottom-sheet may be added in future release. Deep links, not for v1 release (unless it is essentail and my understanding is wrong)
8. **Localization & Accessibility:** Is English-only acceptable long-term, or should all hardcoded UI strings be migrated to `strings.xml` for localization and TalkBack/accessibility audits? Answer: English-only acceptable.
9. **Import Size Limits:** What is the largest realistic CSV/JSON import expected on mobile (e.g., 1,000 vs. 50,000 rows)? This determines whether simple size caps (e.g., 10 MB) suffice or streaming parsing is warranted. Answer: 1,000-5,000.
10. **Import retry semantics (new):** For rows without a slug, should the app assign client-side slugs before upload (making retries idempotent under `skip`), or should it warn the user that retrying after a cancel/timeout may create duplicates? Answer: Make idempotent.

---

## 5. Verification Log (2026-12-09 revision)

Each original finding was checked against the current code (and, for contract items, the read-only backend). Outcomes:

### Confirmed as written (line refs and mechanism accurate)
Repository split-brain (§3.1 Critical) · `ACTION_SEND` re-processing · unsaved form state · empty page after last delete · `ImportChunkException` bypass · export 200-page cap · search length guard · slash-datetime offset ignored · Wrangler `--local` · HTML misattribution / raw Zod details · main-thread import transforms · unbounded import read · R8 disabled · D2D extraction rules · clipboard sensitivity · placeholder IDs · dead `getLink()` / `MIN_TOKEN_EXPIRY_LEAD_MS` · unused plugins & scaffolding · unused strings/colors · duplicated keyboard boilerplate · chart hit-testing · all "What works well" items.

### Confirmed, severity changed
| Finding | Original | Revised | Reason |
| :--- | :---: | :---: | :--- |
| Stale VM state after sign-out | High | Medium | Requires sign-out + re-login in same process; data shown is the user's own prior server. |
| `CancellationException` swallowed | High | Medium | Only the export and connect sites have user-visible effects; ViewModel sites only see cancellation in `onCleared()`. Scope narrowed accordingly. |
| Blocking OkHttp ignores cancellation | High | Merged | Wasted work on search/stats is negligible; the real consequence is the import double-submit, now reported as its own [NEW][High] item with the correct fix. |
| `ImportChunkException` bypasses auth handling | High | Medium | Error is still shown in the import dialog; the next normal request triggers the correct flow. |
| Export truncation | Medium | Low | Only above 100,000 links. |
| Missing search length guard | Medium | Low | Requires pasting >200 chars; error is surfaced, not silent. |
| Slash-datetime offset ignored | Medium | Low | Rare format (`YYYY/MM/DD HH:MM +HH:MM`); preview shows result. |
| New `OkHttpClient` per recreation | High | Merged into Critical | Same root cause; only the first client is pinned by surviving VMs (bounded, not one per rotation); idle OkHttp threads/connections expire on their own. |
| Plaintext prefs fallback | Critical | High | Still app-private storage; removed the incorrect "lock-screen change" trigger. |
| Cleartext HTTP | High | Medium | User must explicitly type `http://`; bare hosts default to HTTPS. |
| R8 disabled | High (security) | Medium (size) | Obfuscation is not a meaningful control for an open client; impact is APK size. Merged with the icons-extended item. |
| Zero Trust secret kept on sign-out | Medium | Owner question (§4 Q5) | Intentional, documented convenience; a product decision. |
| Low test coverage | High | Medium | A coverage gap, not a defect; kept prominent because every High/Critical bug lives in untested code. |
| Oversized files, repo coupling from composables, hardcoded strings, keyboard duplication | Medium | Low | Maintainability preferences, not defects. |
| Main-thread `SecurePreferences` init, export JSON build, QR preview | Medium | Low | Small, one-off costs; the import re-transform remains Medium. |

### Mechanism corrected
- **Unbuffered `MutableSharedFlow`:** The original claim that `emit()` "suspends indefinitely" when the screen is uncollected is wrong — with zero subscribers, `emit` returns immediately and the value is **dropped**. Real impact: lost clipboard copy (Low). It does suspend while the collector is busy in a 10s `showSnackbar`, which only delays a redundant `fetchLinks()`.
- **Stats hidden errors:** Impact is worse than "hidden" — the old period's chart stays visible under the new period label.

### Removed — false positives
- **`ShareScreen.kt:220-224` `ActivityNotFoundException`:** `context.startActivity(Intent.createChooser(...))` always resolves to the system chooser.
- **`LocalClipboardManager` deprecated:** Not deprecated at the pinned Compose BOM `2024.09.00` (Compose UI 1.7.x); the replacement `Clipboard`/`LocalClipboard` API does not exist until Compose UI 1.8 (verified against the cached `ui-android` 1.7.2 artifact).
- **QR preview "never recycled" / `asImageBitmap()` per recomposition:** Bitmaps are GC-managed and need no manual `recycle()`; `asImageBitmap()` is a zero-copy wrapper.
- **Keystore failure on "lock-screen credential change":** The master key is not authentication-bound.

### Removed — over-engineering / no material impact
- **Unencoded path segments (`/links/$id`, `/tokens/$id`):** IDs come only from server responses (UUIDs, `links.ts:75`; `[A-Za-z0-9]{10}` or `"initial"`, `tokens.ts:221-229`).
- **ISO-8601 parser gaps in `DateUtils.parseIsoUtc`:** It parses only server values, which are always `toISOString()` (`redirect/apps/api/src/db/links.ts:192, 236`). The original report already said normal responses were unaffected.
- **Per-frame allocations in `DailyChart` / per-recomposition `SimpleDateFormat` in `LinkRowCard`:** The draw lambda runs on invalidation (selection change), not every frame; `maxOfOrNull` over ≤365 points and one date parse per visible card are negligible. The chart **hit-testing** bug is kept.
- **Uncleaned QR cache files:** One small PNG per slug, overwritten on re-share, inside `cacheDir` (system-evicted).
- **`Locale("", code)` deprecation:** The replacement `Locale.of` needs API 36 (`minSdk = 24`); no action.
- **"DTO/domain boundary" in `Models.kt`:** Already noted as acceptable; downgraded to an observation.

### Added — missed findings
1. **[High]** Launch-time 429/5xx wipes the stored API token (§3.1).
2. **[High]** Cancel/timeout + Retry re-submits an already-committed import chunk, duplicating slug-less links (§3.2).
3. **[Medium-sub]** Token list never loads after `canManageTokens` flips false → true (§3.1, under stale VM state).
4. **[Low]** CSV `M/D/YYYY` assumption silently mis-parses day-first dates ≤ 12 (§3.2).

### Inventory corrections (§1)
- `ExampleUnitTest.kt` has **14** tests (not 12).
- Main Kotlin files: **35** (not 37); the package table already summed to 35.
- Active endpoints: **13** (not 12; the original list itself enumerated 13).
- `settings.gradle.kts:27` is the `include(":app")` line.

> **Note:** `docs/TARGET_BLUEPRINT.md` still references several items removed above (e.g., `addPathSegment` at line 126; bitmap recycling, QR cache cleanup, and memoizing `Path`/`Brush` at lines 242-243). It does not yet include the two new High findings.
