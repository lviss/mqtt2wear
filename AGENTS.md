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
  two complications (`complication/`, one `SHORT_TEXT` and one `RANGED_VALUE` -- see below) that
  render from that cache.

### Android denies tsnet raw netlink access; the fix is a Go-to-Kotlin callback, not just Kotlin-to-Go

A real device got past the ABI issues above only to fail with `tsnet.Up: tsnet: route ip+net:
netlinkrib: permission denied`, matching `avc: denied { bind } ... tclass=netlink_route_socket`
in logcat. This is a known, documented limitation affecting *any* app embedding tsnet (or
anything else calling Go's `net.Interfaces()`) on Android: SELinux's `untrusted_app` domain
denies regular app processes a `NETLINK_ROUTE` socket outright, which is what Go's interface/route
enumeration relies on on Linux. Not specific to this app, and not fixable by any manifest
permission -- there is no permission that grants this to a regular app.

The fix mirrors Tailscale's own Android app (`tailscale-android/libtailscale/net.go`'s
`getInterfaces`, calling back into a Java-side `GetInterfacesAsJson()`), which is the only
confirmed-working pattern found: `tailscale.com/net/netmon.RegisterInterfaceGetter(func() ...)`
lets the embedder replace tsnet's default netlink-based interface enumeration with its own. This
needed the **first Go-to-Kotlin direction** of the gomobile binding in this project (everything
before this was Kotlin calling Go) -- `gomobile/mqtt2wear.go`'s `InterfaceProvider` is a Go
*interface* type with one method, `GetInterfaces() (string, error)`; gomobile generates a real
Java/Kotlin `interface InterfaceProvider { String getInterfaces() throws Exception; }` for it
(confirmed by inspecting the generated sources jar), and `AndroidInterfaceProvider.kt`
(`wear/.../gomobile/`) implements it using `java.net.NetworkInterface` -- a standard, permitted
Java API, since the restriction is specifically on raw netlink, not all interface enumeration.
`TailscaleMqttFetcher.fetchOnce` calls `Mqtt2wear.registerInterfaceProvider(AndroidInterfaceProvider)`
before every `fetchValue` call (cheap and idempotent -- it just replaces the same package-level
Go hook each time, no reason to special-case "only register once").

The JSON shape passed between them (`{"name","index","mtu","flags","addrs":[CIDR, ...]}`) is this
project's own invention, not something tailscale.com defines -- keep the Go-side
`parseInterfacesJSON` and Kotlin-side `AndroidInterfaceProvider.getInterfaces()` in sync by hand
if either one changes. Each `netmon.Interface` is built with `AltAddrs` populated (never left
`nil`) specifically so its `Addrs()` method returns those directly instead of falling through to
the embedded `*net.Interface`'s own `Addrs()` -- which would hit netlink again for the per-
interface address list, even if the top-level interface *list* came from the Kotlin callback.

**Not yet confirmed whether this is the complete fix.** `RegisterInterfaceGetter` covers the
one-shot interface/address enumeration `tsnet.Server.Up()` does at startup; it's untested whether
`netmon`'s ongoing link-change-monitoring (if `tsnet` starts that regardless of this app's
short-lived connect/fetch/disconnect usage pattern) also tries netlink and would need a separate
workaround. If a *different* netlink-related error shows up after this fix (not the exact
`netlinkrib` one above), that's the next thing to look at.

### `tailscale.com/logpolicy.LogsDir` panics on Android with no safe log-state location

Past the netlink fix above, a real device got further and then hit an outright panic
(`panic: no safe place found to store log state`, `SIGABRT`) inside
`tailscale.com/logpolicy.LogsDir`, called from `ipnlocal.NewLocalBackend` during `tsnet.Server.Up`
-- this is unconditional tsnet startup plumbing (persistent-log-ID storage for Tailscale's logging
backend), not something `FetchValue`'s short-lived usage pattern can skip. Reading
`logpolicy.go` (`go/pkg/mod/tailscale.com@<version>/logpolicy/logpolicy.go`) shows why every
fallback it tries fails inside Android's app sandbox: `runtime.GOOS` is `"android"`, which the
function's `switch` doesn't special-case (only `"windows"`/`"linux"`/`"js"` are), so it falls to
the shared default path -- `paths.DefaultTailscaledStateFile()`'s directory (not writable; a
system path), then `os.UserCacheDir()` (errors on Android -- no `$HOME`/`$XDG_CACHE_HOME` in this
sandbox), then `os.Getwd()` (works, but `MkdirTemp`-under-cwd semantics aren't guaranteed
writable either), then finally `os.MkdirTemp("", ...)`, and panics outright if even that fails.

The fix: `LogsDir` checks one override *before* any of that, `os.Getenv("TS_LOGS_DIR")` -- it just
needs `os.Stat` to succeed on an already-existing directory, nothing more. `FetchValue`
(`gomobile/mqtt2wear.go`) sets `os.Setenv("TS_LOGS_DIR", stateDir)` right before constructing the
`tsnet.Server`, reusing the same per-app-private `stateDir` the Kotlin side already creates
(`TailscaleMqttFetcher.fetchOnce`'s `context.filesDir.resolve("tsnet").apply { mkdirs() }`) --
no new directory, no new Kotlin-side plumbing, since that directory already exists and is
writable by the time `FetchValue` runs.

### Joining the tailnet needs its own, longer-than-`timeoutSeconds` budget

Past the two fixes above, a real device's first-ever registration against the self-hosted
Headscale instance logged `LocalBackend state is NeedsLogin; running StartLoginInteractive...`
and then, ~20s later (the UI/poll caller's default `timeoutSeconds`), `tsnet.Up: context deadline
exceeded` -- with no `AuthURL` ever logged by tsnet's own `printAuthURLLoop` in between (that loop
logs the interactive-login URL only when `StatusWithoutPeers().AuthURL != ""`; its absence here
means the auth key itself was never rejected into needing a human to click a link). `tsnet.go`'s
own `Up` has a comment acknowledging exactly this: "even when using an AuthKey we briefly see
\[NeedsLogin\] states. It would be nice to fix." -- a fresh node's first registration (new node
key, control-server round trip, DERP handshake) genuinely can take longer than a UI-facing
default like 20s, especially over a watch's radio; a node that already joined once reconnects far
faster since `stateDir` persists its identity.

Fixed by giving `srv.Up` its own fixed, generous context (60s) separate from the
caller-supplied `timeoutSeconds`, which continues to govern only the MQTT connect/subscribe/wait
phase after the tailnet join succeeds -- not by raising `timeoutSeconds` itself, which would also
(unnecessarily) make every MQTT-phase wait longer. **This did not fix it** -- a real device still
timed out at `tsnet.Up`, confirming registration was genuinely stuck, not merely slow. See the
next entry for the actual diagnostic gap this surfaced and the real fix.

### `tsnet.Server.Logf` being a no-op silently discards every diagnostic that would explain a stuck `tsnet.Up`

After the 60s budget above still timed out, there was no way to tell *why* -- auth key rejected,
control server unreachable, DNS/TLS failure, or genuinely still mid-registration -- because
`FetchValue` set `Logf: func(string, ...any) {}`. Reading `tsnet.go` shows this field is not
cosmetic noise suppression: `doInit`'s `tsLogf` closure (`tsLogf := func(format string, a ...any)
{ ...; if s.Logf == nil { return }; s.Logf(format, a...) }`) is the *only* sink for every internal
subsystem's logging -- it's passed straight into `netmon.New`, `tsd.NewSystem`'s health tracker,
and (transitively, via `ipnlocal.NewLocalBackend`) the control client, netcheck, DERP, magicsock
and wgengine. A nil/no-op `Logf` means all of that -- the actual control-server HTTP response, an
auth-key rejection reason, DNS/TLS errors, DERP connectivity -- is thrown away unconditionally,
with no fallback to Go's default logger. (This is a *different* sink from the handful of
startup/`NeedsLogin`/auth-URL messages already visible in logcat throughout this investigation --
those go through a separate private `s.logf` helper that checks `s.logtail`/`s.UserLogf` and falls
back to the global `log.Printf` on its own, which is why they showed up even with `Logf` muted.)

Fixed by setting `Logf: log.Printf` instead -- the same sink the always-visible messages already
fall back to, which this project's own earlier `panic`/logcat captures already confirm reaches
Android logcat (tag `GoLog`) via Go's stderr.

That restored *some* visibility (`StartLoginInteractiveAs(""): url=false`, `control:
client.Login(10)`) but not enough: a real device then sat completely silent on the `GoLog` tag
for ~50s between `client.Login(10)` and the eventual `context deadline exceeded` -- confirmed via
a truly unfiltered `adb logcat --pid=<pid>` capture (no content grep), ruling out the log being
there but filtered out of what got pasted. That silence is itself surprising: reading
`control/controlclient/auto.go`'s `authRoutine`, its very first action after `Login()` wakes it
(cancelling its wait via `cancelAuthCtxLocked`) is an *unconditional*, pre-network log line
(`c.logf("[v1] authRoutine: loggedIn=%v; wantLoggedIn=%v", ...)`), and nothing in this project,
in `tsnet`, or in `controlclient` wraps/filters `opts.Logf` before handing it to `Auto` -- it's
used as the literal `c.logf` function value. The one place a `[vN]`-prefix convention *is*
filtered (`logtail.Logger.Write`'s `parseAndRemoveLogLevel`, gated by `SetVerbosityLevel`,
default 0) is a dead end here: a real device's own capture included a `[v2]`-containing line from
the WireGuard engine (`wg: [v2] Routine: receive incoming ReceiveIPv4 - stopped`) passing through
untouched, which rules out that mechanism intercepting this sink at all. So the evidence points at
the `authRoutine` goroutine itself being stalled *before* its first log statement -- most likely
blocked acquiring `Auto`'s own mutex -- rather than any logging gap.

Rather than keep chasing that blind, `FetchValue` now polls the backend's status directly
(`srv.LocalClient()`'s `Status(ctx)`, the same mechanism `tsnet.Up`'s own watcher loop observes)
every 3s on a separate goroutine for the duration of the join, logging `BackendState`/`AuthURL`/
`TailscaleIPs` via the same `log.Printf` sink -- ground truth independent of whichever internal
goroutine may or may not be stuck. This polling stays in place permanently (cheap, and useful for
any future join-side issue), but it was a secondary improvement: the actual root cause, found
right after, made the "which goroutine is stuck" question moot.

### Root cause, finally: `InterfaceProvider`'s `AltAddrs` used a custom `net.Addr` type that `netmon` can't actually read

This reproduces on an x86_64 Wear OS *emulator* (no real hardware needed) given a temporary
third `gomobile bind` target, `android/amd64`, added only to the local build for this diagnosis
and reverted before committing -- the shipped build stays `android/arm64,android/arm` only, see
the ABI-mismatch history below for why. Confirmed by temporarily swapping the 60s-join-timeout
and status-poll entries above for the real story: **both fixes were real and stayed in**, but
neither was the reason the join never completed.

The actual bug was reachable without Android at all, which is what made it tractable: a tiny
throwaway `main.go` (never committed -- built in a scratch `cmd/` dir under `gomobile/`, deleted
after) called `mqtt2wear.FetchValue` directly on this Linux sandbox. With no `InterfaceProvider`
registered, a deliberately-invalid auth key against the real public Tailscale coordination server
failed in ~2 seconds with a crisp `invalid key: API key does not exist` -- proving tsnet itself
handles a bad key correctly, and proving the hang was never about key validity. Registering a
**plain-Go, zero-JNI** `InterfaceProvider` (same JSON contract `AndroidInterfaceProvider.kt`
uses, just backed by `net.Interfaces()` directly) before that same call reproduced the *exact*
real-device symptom byte-for-byte: `NeedsLogin` forever, empty `AuthURL`, no error, for the full
timeout. That single substitution -- nothing Android-specific at all -- isolated the bug to the
`InterfaceProvider`/`netmon` plumbing itself, not Android, not JNI, not SELinux, not the auth key.

The logged `link state: interfaces.State{... v4=false v6=false}` was the concrete tell: every
interface's address list came back empty (`ifs={eth0:[]}`) despite the JSON clearly carrying real
addresses. Reading `tailscale.com/net/netmon/state.go`'s `InterfaceList.ForeachInterface` (what
`netmon.GetState` uses to build that `v4`/`v6` summary) found why: it reads each interface's
`Addrs()` through a **type switch with no default case** -- `case *net.IPNet: ...; case
*net.IPAddr: ...` -- and silently drops anything else. `mqtt2wear.go`'s `parseInterfacesJSON` had
invented its own `cidrAddr` type (a `net.IP` + prefix-length pair) to satisfy the `net.Addr`
*interface*, specifically to avoid `*net.IPNet.String()` supposedly reporting the network address
instead of the host address -- **that premise was wrong**: `*net.IPNet.String()` formats directly
from whatever `.IP` is stored in it, not a re-masked value, so a `*net.IPNet` built with the real
host IP round-trips exactly like the custom type intended to. Being a different concrete type
than either case the type switch matches, every address `AltAddrs` carried was invisible to
`ForeachInterface` regardless of platform -- `netmon.State` always computed zero usable
addresses, `HaveV4`/`HaveV6` both false, and (not fully traced further, but consistent with every
symptom) the backend appears to treat that as "no network" and never progresses the login flow
tsnet.Up is waiting on, hence the silent hang with no error and no `AuthURL`.

The fix is a one-line type change: build `&net.IPNet{IP: ip, Mask: net.CIDRMask(ones, bits)}`
instead of the custom `cidrAddr`, using the exact `(ones, bits)` `ipNet.Mask.Size()` already gives
(32/128 total bits, picked automatically for v4/v6 by `net.ParseCIDR`'s own parsing). Confirmed
fixed on the same native-Linux harness: the identical invalid-key-plus-plain-Go-`InterfaceProvider`
scenario that hung before now logs `v4=true` (real addresses recognized) and fails in ~2 seconds
with the same crisp `invalid key: ...` error non-override runs always got. **Not yet re-confirmed
on a real device** -- that harness proved the mechanism conclusively without needing one, but the
real device's own first real end-to-end join (with a real, valid Headscale auth key this time) is
still the first time this exact fix will run on real hardware.

### Building the Go side into the Gradle build

`wear/build.gradle.kts` declares a `bindGomobileAar` `Exec` task that runs `gomobile bind
-target=android/arm64 -androidapi 30` against `/gomobile`, producing an `.aar`
(`wear/build/generated/gomobile/mqtt2wear.aar`) that `:wear` depends on as a plain local
`files(...)` dependency. Real `inputs`/`outputs` are declared (the Go sources/go.mod/go.sum as
inputs, the `.aar` as output) specifically so Gradle's up-to-date checking skips re-running this
when the Go code hasn't changed -- it is not a fast step (~30-90s cold).

**The real fix for a real device's `UnsatisfiedLinkError: dlopen failed: library "libgojni.so"
not found` was building `libgojni.so` for *both* `android/arm64` and `android/arm` in
`bindGomobileAar` -- not the 16KB page-alignment theory this entry originally concluded with, and
not the arm64-v8a-only `abiFilters` restriction it was *then* corrected to. Both earlier
conclusions were wrong, not just incomplete.** Worth keeping the full trail -- each wrong theory
was genuinely plausible given the evidence available at the time, and each one's disproof is what
actually pointed at the next step:

1. A real device crashed on every "Test now" tap with that exact error, despite the APK
   genuinely containing `lib/arm64-v8a/libgojni.so` (confirmed via `unzip -l`).
2. Reproduced on a Wear OS *x86_64 emulator* first -- but that same build loaded fine there,
   which (wrongly) pointed at a 16KB-memory-page mismatch (`readelf -l` on the extracted `.so`
   showed every `LOAD` segment's `Align` at `0x1000`/4096, not `0x4000`/16384; Pixel-family
   devices have been rolling out 16KB-page enforcement). Passing
   `-ldflags=-extldflags=-Wl,-z,max-page-size=16384` to `gomobile bind` did produce a genuinely
   16KB-aligned `.so` (re-verified with `readelf -l` and separately with `zipalign -c -P 16`, both
   clean) -- **and the exact same crash still happened on the real device.** That result is what
   actually disproved the theory; it wasn't a case of "the fix didn't fully work," the diagnosis
   itself was wrong.
3. The real cause: `adb shell getconf PAGE_SIZE` on the actual device returned `4096` (not 16KB
   at all -- the entire premise was never true for this hardware), and `adb shell pm dump
   org.mqtt2wear.wear | grep primaryCpuAbi` returned `armeabi-v7a`. Wear OS runs many apps'
   processes 32-bit by default for memory efficiency, even on 64-bit-capable hardware, and
   `bindGomobileAar` only ever built a 64-bit `libgojni.so` (`-target=android/arm64`) -- a 32-bit
   process has no matching library to load at all. "Not found" was completely accurate, not a red
   herring; the mistake was assuming the device's *chip* being 64-bit meant the *process* was too.
4. Next conclusion, also wrong: restricting `ndk.abiFilters` to `arm64-v8a` only (stripping every
   32-bit native library, ours and the small transitive ones, out of the APK) on the theory that
   the device merely *defaulted to* 32-bit for memory efficiency while still supporting 64-bit.
   `adb install` of that arm64-v8a-only build failed outright with
   `INSTALL_FAILED_NO_MATCHING_ABIS` -- not "installed and still crashed," genuinely rejected at
   install time. That is a materially stronger, different signal than `primaryCpuAbi`: this
   specific device's *build* declares no 64-bit ABI as available at all (regardless of what the
   underlying silicon could theoretically run), so there was never a 64-bit option to default
   away from.
5. The actual fix: build both `android/arm64` and `android/arm` and ship both `.so`s, letting the
   installer pick whichever ABI the device's build actually declares. Confirmed by inspecting the
   built APK's `lib/` directory: both `arm64-v8a/libgojni.so` and `armeabi-v7a/libgojni.so` are
   present (~115MB APK total -- two full copies of the same large Go binary, one per ABI; see the
   "Known tradeoffs" APK-size entry below).

The `-ldflags=-extldflags=-Wl,-z,max-page-size=16384` flag from step 2 was left in place
regardless (harmless, still correct insurance for some other future device that genuinely does
enforce 16KB pages) -- but it was never the fix for *this* bug, and neither was restricting to
one ABI. If "crashes/fails to install on real hardware, works in an x86_64 emulator" ever shows
up again: `adb shell pm dump <pkg> | grep primaryCpuAbi` and actually trying an ABI-restricted
build's install result (not just its crash behavior) are both far cheaper checks than reaching
for ELF-alignment tools, and are what actually answered this.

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

**There is no arm64 Wear OS emulator option in this sandbox, at all** -- confirmed by actually
trying, not assumed. A real `system-images;android-35-ext15;android-wear;arm64-v8a` image
installs fine and an AVD can be created from it, but the emulator binary here refuses to even
start it: `FATAL: Avd's CPU Architecture 'arm64' is not supported by the QEMU2 emulator on x86_64
host` -- no software/TCG cross-arch fallback is available (consistent with the sibling
`castoff-android` project's own note that this sandbox has no `aarch64-linux` builder or QEMU
user-mode emulation configured). This means the x86_64 Wear emulator is genuinely incapable of
reproducing anything that depends on running as actual arm64/aarch64 code -- which is exactly the
armeabi-v7a-vs-arm64-v8a ABI bug above, and was a real factor in chasing the wrong 16KB-page
theory first (the x86_64 emulator "passing" was never going to mean anything for an arm64-ABI-
specific bug, and this is the concrete reason why). For that whole category of bug, a real device
(or real logs/`pm dump` output from one) is the only way forward from this sandbox -- don't spend
time trying to work around the missing arm64 emulator further, it was a genuine dead end.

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

Settings persist immediately on each field edit (no separate Save step) via DataStore, through a
single `saveSettings` helper (`SettingsScreen.kt`) every mutation site calls, which re-derives and
applies the desired `AlarmScheduler` state (`scheduleNext` if enabled-and-configured, `cancel`
otherwise) from the just-saved settings every time. This used to be "only the Enabled toggle's own
handler touches `AlarmScheduler`; every other field edit just writes to DataStore and lets the
next scheduled alarm pick up the new value" -- a deliberate choice to avoid a flurry of
reschedules while someone is still typing through several fields, but it has a real failure mode:
if "Enabled" gets toggled on *before* the rest of the fields are filled in, that handler sees
`isConfigured == false` and calls `cancel()`; once configuration later becomes valid, nothing ever
calls `scheduleNext` again, since nothing but the Enabled toggle ever did. A real user hit exactly
this -- "Test now" worked, "Enabled" was on, but the complication never updated because no alarm
was ever actually scheduled. `SetSettingsReceiver` (below) already had the correct
save-then-resync-every-time pattern; this brought the on-watch UI path in line with it rather than
inventing a new one. The "avoid a flurry of reschedules" concern turned out not to matter in
practice: each reschedule just sets a fresh one-shot alarm for "now" (`FLAG_UPDATE_CURRENT`
replaces whatever was pending), so saving several fields back-to-back is a few redundant
`scheduleNext` calls, not a few redundant actual network fetches.

The "Grant exact-alarm permission" banner had a matching staleness bug: `exactAlarmGranted` was a
`remember { mutableStateOf(...) }` read once at first composition, but granting the permission
happens in a separate system Settings activity (`ACTION_REQUEST_SCHEDULE_EXACT_ALARM`) this screen
never gets a direct callback from -- the banner kept telling the user to grant it even right after
they had. Fixed with a `DisposableEffect` + `LifecycleEventObserver` that re-reads
`AlarmScheduler.canScheduleExactAlarms` on `ON_RESUME`, since returning from that Settings
activity resumes this screen's lifecycle. Not having this permission does not, on its own, stop
the background poll from ever firing -- `AlarmScheduler.scheduleNext` already falls back to
`setAndAllowWhileIdle` (inexact timing) rather than failing outright -- so this banner bug was
cosmetic, not the cause of the alarm never firing.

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
message alongside it, and both complication services (`ComplicationRendering.description`)
surface that failure in the complication's content description (not the glanceable short
text/ring itself) rather than ever showing a blank/error state over a single bad cycle.
`UPDATE_PERIOD_SECONDS` is 0 in the manifest; `PollAlarmReceiver` calls
`ComplicationDataSourceUpdateRequester.requestUpdateAll()` itself right after each cycle, so the
complications are event-driven, not polled by the system on a timer.

Two separate complication data sources, not one service supporting both complication types:
`TextValueComplicationService` (`SHORT_TEXT`) and `PercentValueComplicationService`
(`RANGED_VALUE`, the system's ring/progress-bar style), each its own manifest `<service>` with
its own `SUPPORTED_TYPES` meta-data and label (`complication_label_text`/
`complication_label_percent`). A watch face's complication slot has a fixed rendering style baked
in by the watch face itself (confirmed from a real user's report: slots show their ring/text
preview *before* a provider is even picked, and there is no "choose a style" step) -- each slot's
own provider picker only lists data sources that support the type that slot wants. One combined
service supporting both types would have shown up identically-named in both a text slot's and a
ring slot's picker with no way to tell which rendering was being chosen; two differently-labeled
services make that unambiguous. Shared rendering logic (`display`/`description`) lives in
`ComplicationRendering.kt`; `PollAlarmReceiver` requests an update for both services after every
poll regardless of which one (if either) is actually assigned to a slot right now --
`requestUpdateAll()` on an unassigned data source is a harmless no-op.

`PercentValueComplicationService` hardcodes a plain 0-100 range (this app's original and still
primary use case, a percentage) rather than trying to infer bounds for an arbitrary custom MQTT
value; `onComplicationRequest` returns `null` whenever the cached value doesn't parse as a `Float`
(a free-text custom value has no sensible position on a 0-100 ring) or nothing has synced yet,
rather than fabricating a 0% that would look like real data -- the slot just keeps showing
whatever it last had in that case.

### Known tradeoffs worth being upfront about

- **APK size**: ~115MB (confirmed via a real local build) -- two full copies of the embedded Go
  runtime plus `tsnet`'s dependency tree (`wireguard-go`, gVisor's userspace network stack), one
  per ABI (`arm64-v8a` and `armeabi-v7a`; see the ABI-filtering history below for why both are
  needed and an arm64-only build is not an option). This is the real cost of removing the phone
  and its own, separately-installed Tailscale app from the picture; not something trimmed away
  without losing the point of embedding `tsnet` at all.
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
  Both complication services extend `SuspendingComplicationDataSourceService` instead, which is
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
