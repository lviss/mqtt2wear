# mqtt2wear

[![Get it on Obtainium](https://raw.githubusercontent.com/ImranR98/Obtainium/main/assets/graphics/badge_obtainium.png)](https://apps.obtainium.imranr.dev/redirect?r=obtainium://add/https://github.com/lviss/mqtt2wear)

Show one MQTT topic's value as a Wear OS watch-face complication — nothing else involved. No
phone app, no pairing, no background sync of any kind between devices. The watch joins your
Tailscale network directly and reads the value itself.

Built originally to show a Tesla's battery percentage on a Pixel Watch 3, but there's nothing
Tesla-specific about it: point it at any broker/topic and it'll show whatever's there.

## How it works

The watch wakes up on a schedule you pick (1/5/10/30 minutes), joins your tailnet using an
embedded userspace Tailscale client, connects to your MQTT broker, reads the topic's retained
value, disconnects from both, and leaves the tailnet — then goes back to sleep until the next
cycle. It never holds a connection open.

This app used to be a phone+watch pair, with the phone relaying MQTT data to the watch over
Android's Wear Data Layer. That path turned out to be fundamentally broken on a GrapheneOS phone
— Android's `CompanionDeviceManager` rejects a non-Google-attested phone's secure channel outright,
which both of Android's Wear sync APIs depend on, and no permission or workaround fixes that; see
[AGENTS.md](AGENTS.md) for the full story. Removing the phone from the picture entirely sidesteps
it, and is arguably the better design anyway — one less thing to pair, one less thing that can
silently stop syncing.

## Installing

Pick one:

- **Download from Obtainium** — Obtainium checks GitHub for updates and is free & open-source. Use
  the badge above, or add `https://github.com/lviss/mqtt2wear` directly. Turn on **"Include
  prereleases"** if you want to track a specific pull request's build instead of only tagged
  releases.
- **Download a release** — see the [Releases page](https://github.com/lviss/mqtt2wear/releases)
  for a signed APK attached to each tagged release (`mqtt2wear-vX.Y.Z.apk`) and to each open pull
  request's pre-release.
- **Build it yourself** — see "Building" below.

Install the APK on the **watch itself** — not the phone (there is no phone app). `adb install`
over Wi-Fi debugging is the easiest way to sideload onto a watch, since it won't show up as a
normal USB-connected install target.

## Setting it up

Everything is configured on the watch — there's no companion app to do it from. Long-press the
watch face, open mqtt2wear, and tap through each row:

1. **Tailscale auth key** — generate one in your [Tailscale admin console](https://login.tailscale.com/admin/settings/keys).
   A reusable, non-expiring key is the least annoying choice for a device you won't want to
   re-authenticate by hand.
2. **Login server URL**, only if you run your own [Headscale](https://headscale.net/) instead of
   Tailscale's own coordination server — leave it blank otherwise.
3. **Broker host**, **port**, **topic** (plus username/password and TLS if your broker needs
   them).
4. Optionally a **JSON field** path (e.g. `battery.percent`) if your topic's payload is a JSON
   object rather than a plain number/string, and a **unit label** (e.g. `%`).
5. Tap **Test now** to confirm the whole cycle — join tailnet, read the value, leave — works
   before relying on the schedule.
6. Pick a **poll interval** and flip **Enabled** on.
7. If it says it needs the exact-alarm permission, tap through to grant it — without it, poll
   timing degrades to "whenever Android feels like it" instead of the interval you picked.
8. Long-press the watch face, edit it, and add the **MQTT value** complication to a slot.

Typing a long auth key or hostname on a watch keyboard is tedious. Tapping a settings row opens
Wear OS's standard text-input picker (keyboard/voice/emoji), which should also offer your phone's
keyboard as an input option if the watch is paired to one. In testing, that on-watch keyboard did
not reliably finish and return what was typed (worth retrying if Google fixes it in a future Wear
OS update) — the reliable fallback is configuring over adb instead:

```sh
adb shell am broadcast -a org.mqtt2wear.wear.action.SET_SETTINGS -p org.mqtt2wear.wear \
  --es authKey "hskey-auth-..." \
  --es controlUrl "https://headscale.example.com" \
  --es host "mqtt.example.com" --ei port 1883 --es topic "tesla/battery" \
  --ez enabled true --ei intervalMinutes 5
```

Only the fields you pass are changed; omit `controlUrl` entirely to leave it at Tailscale's
default. See `SetSettingsReceiver`'s doc comment in the source for the full field list. This is
intentionally unauthenticated (any app on the same watch could also send it) — a deliberate
tradeoff for a personal, single-user device; see AGENTS.md if that stops being true for you.

The complication shows nothing (`--`) until the first successful poll.

## Your MQTT topic needs to retain its value

Each cycle subscribes and waits briefly for a message rather than waiting around for the next
time something happens to publish. Your broker needs to be holding the value as a **retained**
message, so a fresh subscribe gets it immediately. If you're publishing it yourself, publish with
the retain flag set.

## Building

This needs a Go toolchain and `gomobile` in addition to the usual Android build tools, since the
Tailscale client is embedded Go code cross-compiled into an Android library — see
[AGENTS.md](AGENTS.md) for exact setup (including a NixOS-specific NDK-patching step that's
unneeded anywhere else). Once that's in place:

```sh
./gradlew :wear:assembleDebug
```

The APK lands at `wear/build/outputs/apk/debug/wear-debug.apk`.

## Contributing

See [AGENTS.md](AGENTS.md) for architecture notes, the sharper edges (exact-alarm scheduling, the
embedded Go binding, why there's no phone app), and the full story of why.
