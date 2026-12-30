# mqtt2wear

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

Build it yourself - with [Android Studio](https://developer.android.com/studio) installed, open
this project; or from a terminal with JDK 17 and the Android SDK installed:

```sh
./gradlew :mobile:assembleDebug :wear:assembleDebug
```

APKs land at `mobile/build/outputs/apk/debug/mobile-debug.apk` and
`wear/build/outputs/apk/debug/wear-debug.apk`. Install the phone one on your phone and the watch
one on your watch (`adb install` over Wi-Fi debugging works well for the watch, since it won't
show up for a regular USB install).

## Setting it up

1. Open the phone app, fill in your broker's host, port, and topic (plus username/password and
   TLS if your broker needs them).
2. Optionally set a JSON field path (e.g. `battery.percent`) if your topic's payload is a JSON
   object rather than a plain number/string, and a unit label (e.g. `%`) to show next to the
   value on the watch.
3. Tap **Test connection now** to confirm it can read a value before relying on the schedule.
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

## VPN

If your broker is only reachable over something like Tailscale, that's fine - the polling happens
entirely from the phone app using whatever network access the phone already has, so a normal
Tailscale connection on the phone covers it. The watch itself needs no network access and no VPN
of its own.

## Contributing

See [AGENTS.md](AGENTS.md) for architecture notes and the sharper edges (exact-alarm scheduling,
the Data Layer contract, battery tradeoffs).
