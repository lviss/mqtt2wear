# Project agent memory

This file is the project's committed home for project-intrinsic agent knowledge: build, test,
release, architecture, and sharp-edge notes that should travel with the code.

- Quick install/use steps are in [README.md](README.md); this file is the deeper "why" behind
  the non-obvious decisions below it.
- Three Gradle modules: `:common` (the Data Layer wire contract, `org.mqtt2wear.common`, shared
  by both apps so a path/key typo on one side fails to compile rather than silently never
  syncing), `:mobile` (`org.mqtt2wear.mobile`, does all the networking and scheduling), `:wear`
  (`org.mqtt2wear.wear`, does nothing but cache a pushed value and render it as a complication).
  No shared application id between the two apps -- Data Layer sync between a phone and its paired
  watch doesn't require one, only matching path strings in `:common` and both devices actually
  paired via the Wear OS companion app.
- **Why AlarmManager instead of WorkManager**: `PeriodicWorkRequest` has a hard 15-minute floor,
  which can't express this app's 1/5/10-minute options. `mobile/.../alarm/AlarmScheduler` uses
  one-shot exact alarms (`setExactAndAllowWhileIdle`) and `PollAlarmReceiver` reschedules the next
  one itself after each cycle finishes, rather than a single repeating alarm -- that way the
  cadence is relative to when the last poll actually completed, not a fixed wall-clock grid a
  slow/retried poll could drift from. On API 31+, an exact alarm needs the user to have granted
  `SCHEDULE_EXACT_ALARM` (not automatic for an app outside the OS's exempt categories); the
  settings screen surfaces a one-tap grant action, and `AlarmScheduler` falls back to an inexact
  `setAndAllowWhileIdle` rather than silently never firing if it's not granted.
- **Why Eclipse Paho's plain `mqttv3` client, not the Android-service wrapper or a reactive
  client**: the whole poll cycle is connect → subscribe → wait for exactly one message → disconnect,
  never a held-open connection, so there's no need for a library built around a long-lived
  background `Service`. `MqttFetcher.fetchOnce` is synchronous (a `CountDownLatch` released from
  `messageArrived`), which fits cleanly inside `PollAlarmReceiver`'s `goAsync()` window -- a few
  seconds, well under its ~10s budget -- without a foreground service. TLS support is just
  `SSLSocketFactory.getDefault()`; there's no custom CA / cert-pinning path.
- **Your MQTT topic must publish retained.** `fetchOnce` subscribes and waits (default 10s
  timeout) for the *next* message on the topic -- it does not special-case "retained" vs. "live"
  delivery, it just relies on the broker handing back the retained value immediately on
  subscribe, per normal MQTT semantics. A topic that only publishes on change, with nothing
  retained, will time out on every poll unless something happens to publish during that window.
- **A failed poll never touches the watch's cached value.** `PollAlarmReceiver.runPollCycle`
  catches a fetch failure, logs it, and simply reschedules -- it does not push an "error" state to
  the watch. The watch has no way to distinguish "phone hasn't tried in a while" from "phone tried
  and failed" by design; `ValueComplicationService` only ever flags staleness (via
  `updated_at_ms`/`interval_minutes` vs. now, at >3x the interval) in the complication's content
  description, never in the short text itself, so the glanceable value never flickers to a blank
  or error state over a single bad poll.
- **`ComplicationDataSourceService` vs. `SuspendingComplicationDataSourceService`**: the plain
  base class's `onComplicationRequest` is callback-style
  (`(ComplicationRequest, ComplicationRequestListener)`), not a suspend fun -- extending it
  directly with a `suspend fun onComplicationRequest(...)` override compiles as "overrides
  nothing" and fails at the abstract-method-not-implemented check instead (caught by the build
  verification below). `ValueComplicationService` extends
  `androidx.wear.watchface.complications.datasource.SuspendingComplicationDataSourceService`
  instead, which is what actually exposes the suspend-fun override point.
- **`UPDATE_PERIOD_SECONDS` is 0** in the wear manifest's complication `<service>` -- the system
  should never poll this on a timer. Updates are event-driven:
  `ValueListenerService` (manifest-registered via a `DATA_CHANGED` intent filter scoped to
  `Mqtt2WearContract.VALUE_PATH` with a `<data>` tag, so the system can deliver a change without
  the service already running) caches the new value via `ValueStore` and then calls
  `ComplicationDataSourceUpdateRequester.requestUpdateAll()` itself, right after a push lands.
  Deliberately not the simpler `BIND_LISTENER` action: that one delivers every Data Layer event
  regardless of path, and AGP's release-build lint (`WearableBindListener`, an error-severity
  lint check bundled with Play Services) fails `assembleRelease` over it -- confirmed by hitting
  exactly that failure. The `<data>` tag's `android:path` is a plain string literal there's no way
  to share with the `Mqtt2WearContract.VALUE_PATH` Kotlin constant (XML can't reference it); if
  that path ever changes, update both by hand.
- **`:wear`'s `minSdk` is 30 (Wear OS 3+), `:mobile`'s is 26.** The target is a Pixel Watch 3
  (Wear OS 4/5, well above 30), and the complications-data-source-ktx artifact's suspend-friendly
  API already assumes Wear OS 3+; there was no reason to support older watches.
- **No settings UI on the watch at all, by design.** Host/port/topic/credentials/interval are
  phone-only (`SettingsRepository`, DataStore-backed); the watch only ever receives the already-
  resolved display value/unit/interval through the Data Layer (`Mqtt2WearContract`). Interval is
  pushed alongside the value (not just kept phone-side) because `ValueComplicationService` needs
  it to judge staleness.
- **Building on NixOS (this sandbox, not GitHub Actions' Ubuntu runners)**: AAPT2's prebuilt
  binary won't run under the standard dynamic linker (`nix.dev/permalink/stub-ld`). Pass
  `-Pandroid.aapt2FromMavenOverride=/home/ai/android-sdk-test/aapt2-wrapper/aapt2` (a `steam-run`
  FHS-shim wrapper already set up on this machine, the same one documented in the sibling
  `castoff-android` project's AGENTS.md) to every local Gradle invocation that touches resources,
  e.g. `./gradlew assembleDebug -Pandroid.aapt2FromMavenOverride=/home/ai/android-sdk-test/aapt2-wrapper/aapt2`.
  Also needs `NIXPKGS_ALLOW_UNFREE=1` in the environment (steam-run's license) and a
  `JAVA_HOME`/`ANDROID_HOME`/`ANDROID_SDK_ROOT` pointed at a working JDK 17 and
  `/home/ai/android-sdk-test` respectively -- none of these are set by default in this
  environment. GitHub Actions CI needs none of this (plain Ubuntu runners run the prebuilt AAPT2
  fine); don't add the override to `ci.yml`.
- **DataClient's `putDataItem` succeeding does not mean the watch ever receives anything --
  confirmed live on a GrapheneOS phone.** A real debugging session had the phone report success
  on every push (`putDataItem`'s `Task` completed, `NodeClient.connectedNodes` showed the watch
  connected/nearby throughout), while the watch's own `DataClient.getDataItems()` query for the
  same path kept returning completely empty, for as long as was tested. GrapheneOS runs Play
  Services sandboxed/unprivileged rather than as the privileged system component stock Android
  gives it, which plausibly starves whatever background daemon `DataClient`'s eventual-consistency
  sync depends on -- not confirmed as *the* definitive cause, but consistent with every symptom
  observed (Bluetooth-level things like notification mirroring and battery % kept working fine
  throughout, since those don't depend on that daemon). The fix that was shipped regardless of
  root cause: `WatchSync.push` now also sends via `MessageClient.sendMessage` to every node
  `NodeClient.connectedNodes` reports, a direct right-now RPC with no background daemon in the
  loop, alongside the existing `putDataItem` call (kept for its eventual-consistency catch-up
  value if the watch is briefly unreachable at push time). `ValueListenerService` listens on both
  (`onDataChanged` and `onMessageReceived`, two intent-filters on the one manifest-registered
  service) -- either landing is enough. Not yet confirmed whether `sendMessage` actually works
  where `putDataItem` didn't on the GrapheneOS device that surfaced this; if a future session
  reproduces this symptom and `sendMessage` *also* silently fails, that would point away from the
  "background daemon privilege" theory and the two-transport approach would need its own retest
  before trusting either one.
- **XML comments can't contain `--` anywhere, including inside prose, not just as a delimiter.**
  Hit this twice while writing AndroidManifest.xml comments (`... has nothing to show -- see
  AGENTS.md` and `... sample -- must match ...`) -- both failed `processDebugMainManifest` with
  `The string "--" is not permitted within comments`, an XML spec rule the manifest merger
  enforces strictly. Use a semicolon or just a plain period instead of an em-dash-style `--` in
  any manifest XML comment.
- **Debugging a confirmed-successful push that never reaches the watch's own cache**: a real
  session hit exactly this (phone's test button reported success, watch stayed on "Not synced
  yet"). `ValueListenerService`/`ValueStore` only had one way to learn about data -- the live
  `DATA_CHANGED` broadcast -- with zero visibility into whether that broadcast was even reaching
  the watch at all. Fixed two ways, both worth keeping regardless of what the original root cause
  turns out to be: (1) `Log.d`/`Log.w` under tag `Mqtt2WearSync` at every step of
  `ValueListenerService.onDataChanged` (event count, each event's type/path, match/no-match,
  save success) -- `adb logcat -s Mqtt2WearSync:*` on the *watch* is the only way to see whether
  the manifest-registered listener is even being invoked, since nothing on the phone side can
  prove that; (2) `ValueStore.refreshFromDataLayerIfEmpty()`, called from both
  `WearMainActivity`'s first composition and `ValueComplicationService.onComplicationRequest`
  when the cache is empty -- it directly queries `DataClient.getDataItems()` for the current value
  instead of only ever waiting on a future change event, which also fixes a real edge case on its
  own (a cache that's empty because the watch app wasn't installed/listening yet when the phone's
  last push landed, not because nothing was ever pushed). Also switched the manifest's `<data>`
  match from exact `android:path` to `android:pathPrefix`, matching Google's own Data Layer
  manifest-listener sample more literally -- not confirmed as *the* bug, but a plausible one given
  an exact-path mismatch fails completely silently (a non-matching event is just dropped, with no
  error surfaced anywhere), so there was no reason to keep the stricter form unconfirmed-safe.
- **The settings screen's test button pushes to the watch, not just the phone.** It originally
  only called `MqttFetcher.fetchOnce` and showed the result in the UI -- a real user confusingly
  saw "Test" succeed while the watch stayed on "Not synced yet", because nothing on that path
  ever touched `WatchSync`. The watch only ever gets data from an actual `WatchSync.push` call,
  which previously happened only from a completed `PollAlarmReceiver` cycle (i.e. only once
  `enabled` is on and an alarm has actually fired) -- there's no other path. Keep this button
  pushing on success; a "test" that doesn't reach the watch isn't actually testing the thing the
  user cares about.
- No instrumented tests or a real device/emulator pairing test exist yet -- verification so far
  is "all three modules compile and `assembleDebug` produces both APKs" (see above), not an
  end-to-end phone-to-watch sync on real or emulated hardware. A genuine Tailscale-reachability
  test also needs a real broker behind a real tailnet; nothing here simulates that.
- **Release pipeline (`.github/workflows/release.yml`)**: a pushed `vX.Y.Z` tag publishes a
  normal release; every push to an open PR publishes/replaces that PR's own pre-release, tagged
  `pr-<number>` (not a single shared tag across all PRs -- each PR gets an independently
  installable build, and multiple open PRs don't clobber each other). Both paths build the same
  way and land in the same `gh release create`, differing only in `prerelease`/tag/title (see the
  workflow's own "Resolve release metadata" step). A PR's pre-release is deleted when the PR
  closes (merged or not) by the `cleanup-pr-release` job. Both apps' release APKs are copied into
  `release-assets/` and renamed to `mqtt2wear-mobile-<suffix>.apk` / `mqtt2wear-wear-<suffix>.apk`
  before upload -- that "mobile" vs. "wear" substring is the whole naming convention, and it
  exists so Obtainium's per-app "APK filter regex" (set to `mobile` or `wear`) can tell the two
  APKs in one release apart; see README.md's "Installing" section for the user-facing setup.
- **Signing**: both app modules gate a `release` `signingConfig` (and override `debug`'s) on four
  env vars (`ANDROID_DEBUG_KEYSTORE_PATH`/`_PASSWORD`, `ANDROID_DEBUG_KEY_ALIAS`/`_PASSWORD`),
  exactly the `hasStableKeystore` pattern from the sibling `castoff-control` project -- copy
  changes there verbatim rather than inventing a different gating mechanism. The workflow decodes
  the keystore from a repo secret (`ANDROID_DEBUG_KEYSTORE_BASE64`) that does not exist in this
  repo yet; until it's added, `assembleRelease` in CI just produces an unsigned APK (still fine
  for `gh release create`, just can't be installed as an upgrade over a previous signed install).
- **Known Obtainium caveat with reused PR tags**: Obtainium's GitHub source primarily keys "is
  there an update" off the release tag/date, not the APK's own version or a content hash. Because
  a PR's tag (`pr-<number>`) is deleted and recreated on every push rather than changing, a second
  push to an already-tracked open PR is not guaranteed to show up as an available update in
  Obtainium without a manual re-check/reinstall. This is a deliberate, accepted tradeoff (the same
  one other projects publishing a rolling "latest test build" pre-release for Obtainium make), not
  a bug to fix by making every push mint a brand new tag -- that would leave a growing pile of
  stale per-push releases behind for every PR instead of one.
- **PRs from a fork can't publish a release.** GitHub strips write permissions from
  `GITHUB_TOKEN` on `pull_request`-triggered runs when the PR comes from a fork, regardless of
  this workflow's own `permissions:` block -- `gh release create`/`delete` will fail with a
  permissions error on such a PR. This is a solo-maintainer repo where that's not expected to come
  up; if it ever does, the fix is switching the PR half of this workflow to
  `pull_request_target` (with its own, different security considerations), not loosening
  `permissions:` here.

## Maintaining this file

Keep this file for knowledge useful to almost every future agent session in this project.
Do not repeat what the codebase already shows; point to the authoritative file or command instead.
Prefer rewriting or pruning existing entries over appending new ones.
When updating this file, preserve this bar for all agents and keep entries concise.
