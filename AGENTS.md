# Project agent memory

This file is the project's committed home for project-intrinsic agent knowledge: build, test,
release, architecture, and sharp-edge notes that should travel with the code.

- Quick install/use steps are in [README.md](README.md); this file is the deeper "why" behind
  the non-obvious decisions below it.

## Why this is a single standalone watch app, not a phone+watch pair

This project originally shipped as two apps: a phone app polling MQTT and pushing the value to
the watch over Android's Wear Data Layer (`DataClient`/`MessageClient`). **That entire design was
abandoned and removed** after a real debugging session on a GrapheneOS phone + Pixel Watch 3
established the following, conclusively, with logs:

- `DataClient.putDataItem` reported success on every push (the watch showed up as a connected,
  nearby node via `NodeClient`), but the watch's own `DataClient.getDataItems()` query for the
  same path stayed completely empty, for as long as was tested.
- Switching to `MessageClient.sendMessage` (a direct RPC rather than a write to an eventually-
  synced store) failed identically: phone-side success, nothing ever arrived.
- Widening watch-side `adb logcat` to `*:W` (not just this app's own tag) surfaced the real cause,
  three layers below either API: Android's own `CompanionDeviceManager`, in `system_server`,
  rejecting the companion secure channel with `AttestationVerificationException: Failed to verify
  remote attestation`, because GrapheneOS's verified boot is signed with its own keys rather than
  Google's, and Android's attestation classifies that as `SelfSigned` rather than `Verified` --
  confirmed against GrapheneOS's own documentation, which states this is deliberate and not a bug
  on either side. Both `DataClient` and `MessageClient` apparently share this same underlying
  system transport for a paired Wear device, which is why switching APIs changed nothing.

This is a platform policy, not a permission gap or a misconfiguration -- nothing at the app level
(permissions, battery exemptions, cache clears, Bluetooth toggles, API choice) routes around it.
**If you ever see "phone-side push reports success, watch never receives anything" again on some
other device pairing, check this exact failure mode again before assuming it's a new bug** --
widen watch-side logcat to `*:W` and look for `CDM_SecureChannel`/`CDM_AttestationVerifier`/`AVF`
lines, not just this app's own tag.

A rejected idea worth recording so it isn't re-proposed: a direct Bluetooth RFCOMM socket between
the two apps (bypassing Android's Wear APIs entirely) was scoped but rejected specifically because
reliably receiving an incoming connection needs a persistent listener, which realistically means a
foreground service and a notification on *whichever device listens* -- unacceptable on the watch
for battery/UX, and not something either of us wanted to trade onto the phone either.

## Architecture

One Gradle module (`:wear`, `org.mqtt2wear.wear`) plus one Go module (`/gomobile` at the repo
root, not part of the Gradle multi-project build graph in the usual sense -- see below for how
they connect):

- **`/gomobile`**: a Go package embedding Tailscale's `tsnet` (userspace, no `VpnService` --
  **Wear OS does not support `VpnService` at all**; confirmed both by the official Tailscale
  Android app crashing/failing when sideloaded onto Wear OS devices, and separately by multiple
  real community reports that Wear OS ships without a working VPN manager/consent flow) plus a Go
  MQTT client (`eclipse/paho.mqtt.golang`), exposing exactly one function,
  `FetchValue(stateDir, authKey, controlURL, hostname, brokerHost, brokerPort, useTLS, topic,
  username, password, jsonField, timeoutSeconds) (string, error)` -- `controlURL` is the
  coordination server, empty for Tailscale's own default, set for a self-hosted Headscale
  instance (`tsnet.Server.ControlURL`, documented directly on that field). **The entire connect -> subscribe -> wait
  -> disconnect cycle lives in this one Go function, not split across a Kotlin MQTT client driven
  by some bound "dial" primitive** -- `gomobile bind` can only expose a limited set of types
  across the Kotlin/Java boundary (basic types, strings, byte slices), with no way to hand a raw
  `net.Conn`/streaming socket across that boundary for a different-language client to drive.
  `paho.mqtt.golang`'s `ClientOptions.SetCustomOpenConnectionFn` is what routes its TCP connection
  through `tsnet.Server.Dial` instead of the device's normal network; replacing that function also
  replaces paho's own TLS wrapping, so `useTLS` is handled by hand (`tls.Client(...).HandshakeContext`)
  inside the same custom dial function rather than relying on paho's default behavior.
- **`:wear`** does everything else: on-watch settings (`settings/`, DataStore-backed, no
  companion app of any kind -- see below for how text entry works without one), an exact-alarm
  poll cycle (`alarm/`, the same self-rescheduling-one-shot-alarm pattern this project has always
  used, now firing entirely on-watch), a thin Kotlin wrapper around the Go binding
  (`gomobile/TailscaleMqttFetcher.kt`), a local result cache (`cache/ValueStore.kt`), and the
  complication (`complication/ValueComplicationService.kt`) that renders from that cache.

### Building the Go side into the Gradle build

`wear/build.gradle.kts` declares a `bindGomobileAar` `Exec` task that runs `gomobile bind
-target=android/arm64 -androidapi 30` against `/gomobile`, producing an `.aar`
(`wear/build/generated/gomobile/mqtt2wear.aar`) that `:wear` depends on as a plain local
`files(...)` dependency. Real `inputs`/`outputs` are declared (the Go sources/go.mod/go.sum as
inputs, the `.aar` as output) specifically so Gradle's up-to-date checking skips re-running this
when the Go code hasn't changed -- it is not a fast step (~30-90s cold).

**`gomobile bind`'s default output is only 4KB-page-aligned, which real Pixel Watch 3 hardware
cannot load at all.** A real device test crashed on the very first "Test now" tap with
`java.lang.UnsatisfiedLinkError: dlopen failed: library "libgojni.so" not found` -- despite the
APK genuinely containing `lib/arm64-v8a/libgojni.so` (confirmed via `unzip -l`). Reproduced on a
Wear OS *emulator* first, but the emulator (x86_64, 4KB pages) loaded the same build fine, which
pointed straight at a 16KB-page mismatch rather than a packaging bug -- `readelf -l` on the
extracted `.so` confirmed every `LOAD` segment's `Align` column read `0x1000` (4096), not `0x4000`
(16384). Pixel Watch 3's hardware enforces 16KB memory pages (the same rollout Google's done on
Pixel 8+ phones), and a dynamic linker on such a device cannot map a 4KB-aligned library at all --
it just reports "not found," nothing more specific, which reads exactly like a packaging/path
problem rather than an alignment one. The flag `bindGomobileAar` passes,
`-ldflags=-extldflags=-Wl,-z,max-page-size=16384`, is the fix: it's forwarded through Go's
external-linking step to the NDK's own `lld`, which is what actually lays out the final `.so`'s
ELF segments for a `c-shared` buildmode -- NDK r27's own "16KB by default" behavior (if that's
even accurate for other build systems) does not carry over automatically to Go's own linker
invocation. Confirmed fixed by rebuilding and re-running `readelf -l` on the real packaged APK's
`lib/arm64-v8a/libgojni.so`: every `LOAD` segment's `Align` now reads `0x4000`. If this class of
bug ever resurfaces (a library present in the APK that still won't `dlopen`, works in an x86_64
emulator but not on real arm64 hardware), check `readelf -l <the .so> | grep LOAD` before
suspecting a packaging/Gradle issue.

Needs on `PATH`/in the environment, for both local dev and CI (`.github/actions/setup-gomobile`
handles this for CI): `go`, `gomobile` (`go install golang.org/x/mobile/cmd/gomobile@latest`),
and `ANDROID_NDK_HOME` pointed at an installed NDK (CI pins `ndk;27.3.13750724` via `sdkmanager`
for reproducibility; match that locally rather than whatever happens to be newest).

**NixOS-only**: the NDK's prebuilt `clang`/`clang++`/etc. binaries won't run under NixOS's
standard dynamic linker (`nix.dev/permalink/stub-ld`) -- the exact same category of problem this
project already hit with AAPT2 (see the entry below), but the `steam-run`-wrapper trick used there
doesn't scale well here since a Go cgo Android build invokes many different NDK binaries, not
just one. Instead, `nix-shell -p autoPatchelfHook -p stdenv.cc.cc.lib -p zlib -p ncurses -p
libxml2 --run "autoPatchelf <path to the NDK's toolchains/llvm/prebuilt/linux-x86_64 dir>"`
patches every ELF binary under that directory in place to run natively (it resolves missing
shared-library dependencies against the given nixpkgs packages). It will report failure at the
end over the NDK's bundled Python interpreter's C extension modules (`_crypt`/`_bz2`/`_curses*`)
-- those are irrelevant noise (nothing here uses the NDK's bundled Python), not a sign the actual
patching failed; confirm by just running `clang --version` directly afterward. This needs doing
once per NDK install, not per build. GitHub Actions' Ubuntu runners need none of this -- the
prebuilt NDK binaries just run there.

### Testing on a Wear OS emulator in this sandbox (no real hardware needed for most of this)

A real Wear OS AVD works fine here and is how the 16KB-alignment bug above was actually found and
fixed, without needing the captain to keep manually testing and reporting back failures. Setup,
once: `system-images;android-35-ext15;android-wear;x86_64` is already installed under
`/home/ai/android-sdk-test`; create an AVD with `avdmanager create avd -n wear_test -k
"system-images;android-35-ext15;android-wear;x86_64" -d wearos_large_round`. Launch with the same
`steam-run`-wrapped `emulator` pattern the sibling `castoff-android` project's AGENTS.md documents
for its own phone AVD (`steam-run .../emulator/emulator -avd wear_test -no-window -no-audio
-no-boot-anim`), then `adb-wrapped wait-for-device` + poll `getprop sys.boot_completed`.

Three sharp edges specific to this, all hit for real:
- **Must launch the emulator via the harness's own backgrounding** (this tool's
  `run_in_background: true`), not `nohup ... & disown` inside a single Bash call -- the latter
  gets killed the moment that Bash tool call returns, before the emulator finishes booting.
- **The Wear OS emulator boots straight into the charging-dock UI**
  (`ChargingActivity`/`com.google.android.wearable.sysui`), which steals foreground focus from
  anything else, including an app started with `adb shell am start`. Run `adb shell dumpsys
  battery unplug` first, then start the app -- `dumpsys window | grep mCurrentFocus` confirms
  which one actually has focus before trusting anything about on-screen state.
- **`adb pull`/`adb push` through this box's `steam-run`-wrapped `adb` silently fail into a
  different, isolated `/tmp`** than this shell's own `/tmp` (steam-run's FHS sandbox gives it its
  own private one) -- `adb pull x /tmp/foo` reports success but the file is unreachable from
  here. Pull to a path under `/home/ai/` (or anywhere else outside `/tmp`) instead.

`adb shell uiautomator dump` + `adb pull` + reading the resulting XML is a perfectly good way to
inspect on-screen state headlessly (no real display needed); `adb shell input tap <x> <y>` /
`input swipe` (compute coordinates from the dump's `bounds="[x1,y1][x2,y2]"` attributes) drives
it. `adb shell input text` for RemoteInput specifically is still unverified either way -- the
emulator wasn't used to chase that one; see the RemoteInput entry above.

### On-watch settings, with no companion app

All settings (host/port/topic/credentials/Tailscale auth key/JSON field/unit label/poll interval)
are entered directly on the watch -- there is deliberately no phone app to configure this from
(the same broken sync this whole architecture exists to avoid would have applied equally to
settings, not just data; see above). Text entry uses Android's standard remote-input flow
(`android.app.RemoteInput` + `androidx.wear.input.RemoteInputIntentHelper`,
`-> startActivityForResult`), not an inline Compose text field -- Wear OS has no persistent
on-screen keyboard overlay the way phones do, so free text entry always goes through this
dedicated system activity (which happens to also offer "use your phone's keyboard" as one of its
input options when a phone is paired, a platform feature with nothing to do with, and unaffected
by, the Data Layer issue above). The artifact `androidx.wear:wear-input` (not `wear-remote-input`,
which doesn't exist at that coordinate -- confirmed against Google's Maven group index) provides
`RemoteInputIntentHelper`.

Settings persist immediately on each field edit (no separate Save step) via DataStore; only the
**Enabled** toggle's own handler touches `AlarmScheduler` (schedule on enabling + configured,
cancel otherwise) -- every other field edit just writes to DataStore and lets the next scheduled
alarm pick up the new value when it fires, avoiding a flurry of reschedules while someone is still
typing through several fields.

**`SettingsScreen` must observe `store.settings` live (`collectAsState`), not read it once.** It
originally did `var settings by remember { mutableStateOf<Settings?>(null) }` plus
`LaunchedEffect(Unit) { settings = store.current() }` -- a one-shot snapshot at first
composition. That looked fine until `SetSettingsReceiver` (below) started writing to the same
DataStore from outside this screen: a real test sent the broadcast, it wrote successfully, and
the already-open screen never noticed, since nothing was telling Compose to re-read. Fixed by
making `store.settings.collectAsState(initial = Settings())` the single source of truth for
`current`, with every mutation site just calling `store.update(...)` and trusting the collected
Flow to reflect it back, rather than also reassigning a separate local var. If a future change
to this screen ever reintroduces a local copy of settings that only syncs from DataStore once,
this exact bug comes back.

**The on-watch RemoteInput keyboard did not reliably finish and return a result in real-device
testing** (confirmed on a Pixel Watch 3, driving it via `adb shell input text` to inject a long
auth key): pressing the tiny keyboard's own send button returned to the picker screen
(emoji/mic/keyboard) rather than finishing the whole remote-input activity and handing a result
back to our `ActivityResultLauncher` -- nothing on our side ever saw a result, matching the
observed "looks like it did nothing" symptom exactly. Not confirmed whether this is specific to
`adb`-injected text (plausible: the tiny keyboard might only enable its own "done"/checkmark
action via the normal IME-commit codepath, which synthetic `input text` key events may not
trigger the same way genuine touch input does) or a broader issue with this RemoteInput flow on
this Wear OS version -- if a future session gets a chance to test with genuine on-watch typing or
a connected phone's keyboard, that would narrow it down further. Either way, `SetSettingsReceiver`
(`settings/SetSettingsReceiver.kt`, an exported `BroadcastReceiver` for
`org.mqtt2wear.wear.action.SET_SETTINGS`) exists as a working, adb-driven alternative that sets
any subset of fields directly via DataStore, bypassing this UI path entirely -- see its own doc
comment for the exact command. It is deliberately unauthenticated (no custom permission): nothing
stops another app on the same watch from also sending it this broadcast and changing these
settings, including the Tailscale auth key. Accepted as reasonable for a personal,
single-user-controlled device; revisit (a signature-level permission, most likely) if that
assumption ever stops holding. The RemoteInput UI itself stays in place regardless -- it may
still work fine for actual human typing (voice, a connected phone's keyboard) even if the `adb`-
driven repro above couldn't complete it; it's just no longer the *only* way in.

**`adb shell am broadcast -a <action>` with no explicit target silently does nothing for a
custom action, with no error anywhere.** A real report of "ran the broadcast command, `result=0`,
settings never changed" traced to exactly this: reproduced live on a Wear OS emulator (`wear_test`
AVD, `system-images;android-35-ext15;android-wear;x86_64`) by sending the exact same command and
watching `adb logcat` -- the broadcast gets enqueued and `am` reports `result=0` regardless of
whether any receiver actually ran, because Android (API 26+) drops *implicit* broadcasts to
manifest-declared receivers for any action that isn't on the OS's small built-in exemption list
(`BOOT_COMPLETED` and a few others; a custom action like `org.mqtt2wear.wear.action.SET_SETTINGS`
is never on it). Adding `-p org.mqtt2wear.wear` (or a fully explicit `-n
org.mqtt2wear.wear/.settings.SetSettingsReceiver`) to the command fixes it immediately, confirmed
via `uiautomator dump` showing the setting change land with no app restart needed. Both
`README.md` and `SetSettingsReceiver`'s own doc comment carry the corrected command with `-p`
included -- if this regresses (someone "simplifies" the example back to just `-a`), it will look
identical to working (`result=0`, no error) while silently doing nothing again.

### Why AlarmManager instead of WorkManager

`PeriodicWorkRequest` has a hard 15-minute floor, which can't express this app's 1/5/10-minute
options. `alarm/AlarmScheduler` uses one-shot exact alarms (`setExactAndAllowWhileIdle`) and
`PollAlarmReceiver` reschedules the next one itself after each cycle finishes, rather than a
single repeating alarm -- that keeps the cadence tied to when the last poll actually completed,
not a fixed wall-clock grid a slow/retried poll could drift from under Doze. On API 31+, an exact
alarm needs the user to have granted `SCHEDULE_EXACT_ALARM`; the settings screen surfaces a
one-tap grant action, and `AlarmScheduler` falls back to an inexact `setAndAllowWhileIdle` rather
than silently never firing if it's not granted.

**A real, currently-unverified timing risk**: the whole poll cycle (join tailnet, fetch MQTT,
leave tailnet) runs inside `BroadcastReceiver.goAsync()`'s background execution window, same as
this project's phone-side poll cycle always did for its MQTT-only fetch -- deliberately, to avoid
a foreground-service notification, matching the explicit stance that rejected the Bluetooth-socket
alternative above for the same reason. `goAsync()`'s safe window is not a hard guaranteed
duration. A first-ever tailnet connect (registering a brand new node identity) is plausibly slower
than a warm reconnect using already-persisted keys, and could in principle run long enough to get
killed mid-fetch on a bad network. If that happens, the cycle simply fails and retries next
interval -- the same "fail and retry" policy every other poll failure already gets -- but this has
not been specifically measured against real `goAsync()` kill timing on real hardware; if poll
reliability issues ever surface specifically on first-run/fresh-install, look here first.

### `ValueStore` / complication staleness

`cache/ValueStore.kt` keeps the last successful value/unit plus the most recent error message (if
any) -- a failed poll does not clear the last-known-good value, it just records the failure
message alongside it, and `ValueComplicationService` surfaces that failure in the complication's
content description (not the glanceable short text itself) rather than ever showing a blank/error
state over a single bad cycle. `UPDATE_PERIOD_SECONDS` is 0 in the manifest; `PollAlarmReceiver`
calls `ComplicationDataSourceUpdateRequester.requestUpdateAll()` itself right after each cycle, so
the complication is event-driven, not polled by the system on a timer.

### Known tradeoffs worth being upfront about

- **APK size**: ~65-75MB (confirmed via a real local build), overwhelmingly the embedded Go
  runtime plus `tsnet`'s dependency tree (`wireguard-go`, gVisor's userspace network stack). This
  is the real cost of removing the phone and its own, separately-installed Tailscale app from the
  picture; not something trimmed away without losing the point of embedding `tsnet` at all.
- **First-ever setup requires a real Tailscale auth key**, generated by hand in the Tailscale
  admin console -- there is no interactive browser-based login flow wired up (deliberately: that
  would be painful to drive on a watch screen, and a pre-generated reusable auth key is the
  standard pattern for this class of embedded/headless device anyway).

## Build/tooling sharp edges unrelated to any of the above

- **`yes | sdkmanager --install ...` fails under `pipefail`**, which is the default shell mode
  for a GitHub composite action's `run:` steps (`bash -e -o pipefail`). `sdkmanager` stops reading
  stdin once it's done consuming license prompts, SIGPIPE's `yes`, and `pipefail` reports that
  SIGPIPE as the whole pipeline failing even though `sdkmanager` itself exits 0 -- confirmed live
  in CI (`.github/actions/setup-gomobile`), not reproduced locally since a plain interactive shell
  isn't running under `pipefail`. Fix: `(yes || true) | sdkmanager ...` so `yes`'s exit status is
  never the one `pipefail` latches onto.

- **XML comments can't contain `--` anywhere, including inside prose, not just as a delimiter.**
  Hit repeatedly while writing `AndroidManifest.xml` comments with an em-dash-style `--` in the
  prose -- every time, `processDebugMainManifest` fails with `The string "--" is not permitted
  within comments`, an XML spec rule the manifest merger enforces strictly. Use a semicolon or a
  plain period instead of `--` in any manifest XML comment.
- **On NixOS, AAPT2's prebuilt binary won't run under the standard dynamic linker** (same root
  cause as the NDK note above, different fix: here, pass
  `-Pandroid.aapt2FromMavenOverride=/home/ai/android-sdk-test/aapt2-wrapper/aapt2` (a `steam-run`
  wrapper already set up on the machine this was developed on) to any local Gradle invocation that
  touches resources. Needs `NIXPKGS_ALLOW_UNFREE=1` in the environment (steam-run's license) and a
  working `JAVA_HOME`/`ANDROID_HOME`/`ANDROID_SDK_ROOT`. GitHub Actions CI needs none of this.
- `ComplicationDataSourceService`'s plain base class has a callback-style
  `onComplicationRequest(ComplicationRequest, ComplicationRequestListener)`, not a suspend fun --
  extending it directly with a `suspend fun onComplicationRequest(...)` override compiles as
  "overrides nothing" and fails at the abstract-method-not-implemented check instead.
  `ValueComplicationService` extends `SuspendingComplicationDataSourceService` instead, which is
  what actually exposes the suspend-fun override point.
- `Tasks.await(...)` (Play Services' blocking helper) asserts it is never called on the main
  thread and throws `IllegalStateException` if it is -- a real bug here (since fixed/since
  removed along with the Data Layer code it was in) came from calling it inside a `suspend fun`
  invoked from a Compose `LaunchedEffect`, which runs on Compose's main dispatcher; marking a
  function `suspend` does not by itself move blocking work off whatever dispatcher called it. Not
  currently used anywhere in this codebase (no more Play Services dependency at all), but worth
  remembering if any future Play-Services-based API gets added back.

## Release pipeline (`.github/workflows/release.yml`)

A pushed `vX.Y.Z` tag publishes a normal release; every push to an open PR publishes/replaces
that PR's own pre-release, tagged `pr-<number>` (not a single shared tag across all PRs -- each
PR gets an independently installable build). Both paths build the same way and land in the same
`gh release create`, differing only in `prerelease`/tag/title. A PR's pre-release is deleted when
the PR closes (merged or not) by the `cleanup-pr-release` job. Now that there's only one APK per
release (`mqtt2wear-<suffix>.apk`), there's no Obtainium filter-regex naming convention needed --
that was only ever required to disambiguate the phone and watch APKs that used to ship together.

**Signing**: gated on four env vars (`ANDROID_DEBUG_KEYSTORE_PATH`/`_PASSWORD`,
`ANDROID_DEBUG_KEY_ALIAS`/`_PASSWORD`), decoded in CI from the repo secret
`ANDROID_DEBUG_KEYSTORE_BASE64`. Until that secret exists, `assembleRelease` just produces a
valid but unsigned APK -- still fine for `gh release create`, just can't install as an upgrade
over a previously signed install.

**Known Obtainium caveat with reused PR tags**: Obtainium's GitHub source primarily keys "is
there an update" off the release tag/date, not the APK's own version or a content hash. Because a
PR's tag is deleted and recreated (not changed) on every push, a second push to an already-tracked
open PR is not guaranteed to show up as an available update in Obtainium without a manual
re-check/reinstall -- a deliberate, accepted tradeoff, not a bug to fix by minting a new tag per
push (that would just pile up stale releases per PR instead of one).

**PRs from a fork can't publish a release** -- GitHub strips write permissions from
`GITHUB_TOKEN` on `pull_request`-triggered runs from a fork, regardless of this workflow's own
`permissions:` block. Not expected to come up on this solo-maintainer repo; if it does, the fix is
switching the PR half of this workflow to `pull_request_target`, not loosening `permissions:`.

## Maintaining this file

Keep this file for knowledge useful to almost every future agent session in this project.
Do not repeat what the codebase already shows; point to the authoritative file or command instead.
Prefer rewriting or pruning existing entries over appending new ones.
When updating this file, preserve this bar for all agents and keep entries concise.
