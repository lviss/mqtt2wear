# mqtt2wear

[![Get the phone app on Obtainium](https://raw.githubusercontent.com/ImranR98/Obtainium/main/assets/graphics/badge_obtainium.png)](https://apps.obtainium.imranr.dev/redirect?r=obtainium://add/https://github.com/lviss/mqtt2wear)

Relay one MQTT topic to a Wear OS watch-face complication, without the watch needing to connect
to anything itself.

Built originally to show a Tesla's battery percentage on a Pixel Watch 3, but there's nothing
Tesla-specific about it: point it at any broker/topic and it'll show whatever's there.

## How it works

Two apps:

- **Phone app** - connects to your MQTT broker on a schedule you pick (1/5/10/30 minutes), reads
  the topic's retained value, and pushes it to the watch. This is also where you configure
  host/port/topic/credentials, so it's the one place that needs network access to your broker -
  handy if that broker is only reachable over a VPN like Tailscale, since the phone's VPN already
  covers it.
- **Watch app** - does nothing but cache whatever the phone last sent and offer it as a
  complication (`MQTT value`) you can add to any watch face. No network code on the watch at all.

The phone connects, reads one retained message, and disconnects - it never holds an MQTT
connection open, which is what makes the "poll every N minutes" battery tradeoff meaningful rather
than cosmetic.

## Installing

Pick one:

- **Download from Obtainium** - Obtainium checks GitHub for updates and is free & open-source.
  Add this repo as **two separate apps** in Obtainium, one per APK, since each release has both:
  - Phone app: use the badge above, or add `https://github.com/lviss/mqtt2wear` and set
    **"APK filter regex"** (in that app's Obtainium settings) to `mobile`.
  - Watch app: same repo URL, but with the filter regex set to `wear`. Obtainium currently only
    installs to the device it's running on, so install this on the *watch itself* (via its own
    Play Store or sideloaded), not from the phone.

  Turn on **"Include prereleases"** for either app if you want to track a specific pull request's
  build instead of only tagged releases - see "Releases and pre-releases" below.
- **Download a release** - see the [Releases page](https://github.com/lviss/mqtt2wear/releases)
  for signed APKs attached to each tagged release (`mqtt2wear-mobile-vX.Y.Z.apk` and
  `mqtt2wear-wear-vX.Y.Z.apk`) and to each open pull request's pre-release.
- **Build it yourself** - with [Android Studio](https://developer.android.com/studio) installed,
  open this project; or from a terminal with JDK 17 and the Android SDK installed:

  ```sh
  ./gradlew :mobile:assembleDebug :wear:assembleDebug
  ```

  APKs land at `mobile/build/outputs/apk/debug/mobile-debug.apk` and
  `wear/build/outputs/apk/debug/wear-debug.apk`.

Install the phone APK on your phone and the watch APK on your watch (`adb install` over Wi-Fi
debugging works well for the watch, since it won't show up for a regular USB install).

## Setting it up

1. Open the phone app, fill in your broker's host, port, and topic (plus username/password and
   TLS if your broker needs them).
2. Optionally set a JSON field path (e.g. `battery.percent`) if your topic's payload is a JSON
   object rather than a plain number/string, and a unit label (e.g. `%`) to show next to the
   value on the watch.
3. Tap **Test & push to watch now** to confirm it can read a value *and* immediately push it to
   the watch, rather than waiting for the schedule.
4. Pick a poll interval and flip **Enabled** on, then **Save**.
5. On Android 12+, if the app says it needs the exact-alarm permission, tap through to grant it -
   without it, poll timing degrades to "whenever Android feels like it" instead of the interval
   you picked.
6. On the watch, long-press the watch face, edit it, and add the **MQTT value** complication to a
   slot.

The watch shows nothing (`--`) until the phone's first successful poll reaches it.

## Your MQTT topic needs to retain its value

The phone connects, subscribes, and waits briefly for a message - it doesn't wait around for the
next time something happens to publish. Your broker needs to be holding the value as a **retained**
message, so a fresh subscribe gets it immediately. If you're publishing it yourself, publish with
the retain flag set.

## Releases and pre-releases

Every push to an open pull request builds both APKs and publishes them as that PR's own GitHub
**pre-release**, tagged `pr-<number>` - handy for trying out a change before it's merged. Pushing
a `vX.Y.Z` tag publishes a normal (non-prerelease) release instead. Both are built by
[`.github/workflows/release.yml`](.github/workflows/release.yml); see [AGENTS.md](AGENTS.md) for
how the two differ and a real caveat around Obtainium not always noticing a PR's pre-release was
replaced.

## VPN

If your broker is only reachable over something like Tailscale, that's fine - the polling happens
entirely from the phone app using whatever network access the phone already has, so a normal
Tailscale connection on the phone covers it. The watch itself needs no network access and no VPN
of its own.

## Contributing

See [AGENTS.md](AGENTS.md) for architecture notes and the sharper edges (exact-alarm scheduling,
the Data Layer contract, battery tradeoffs).
