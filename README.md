# HassBle

A system that turns a smartphone into a **BLE → Home Assistant gateway**.
It consists of two parts: a **Smart Android app (similar to the Companion app)** and a **Home Assistant bridge component**.

Instead of forwarding all raw packets (like ESPHome Bluetooth Proxy does), it parses and filters packets on the phone, sending **only changed sensor values** to Home Assistant, where they are exposed as **native entities**. Configuration is **imported from a local `config.yaml` and stored encrypted on the phone**, and users **select which sensors** to apply.
It **does not use MQTT**, relying solely on the existing Home Assistant URL + access token (no additional ports required).

## Screenshots

| Gateway | Sensors | Logs |
|:---:|:---:|:---:|
| ![Gateway tab](docs/screenshots/gateway.png) | ![Sensors tab](docs/screenshots/sensors.png) | ![Logs tab](docs/screenshots/logs.png) |
| HA URL, OAuth, start/stop gateway | Local YAML, devices, sensor toggles | Live BLE/WS event log with filters |

## Architecture

```
[Android App: The Brain]             WebSocket          [HA Component ws_bridge: Generic Bridge]
  Load encrypted local config.yaml + bundled presets  ◀──(HA WS API)──▶     Create entities upon receiving declaration
  Scan Ads / GATT / OBD polling                         Update entities upon receiving state
  Raw -> Decode -> Value filter                         Relay commands for switch/number/select/button
  Only declare/send selected sensors                    (No BLE/format knowledge, generic)
```

- Since only the phone has BLE, the **BLE I/O + config/decoding/filtering/selection is handled by the app**, while **Home Assistant only handles entity creation and updates**.
- `ws_bridge` is not BLE-specific but **generic** — any authenticated WebSocket client can create entities if it matches the protocol. This follows the same pattern as the Home Assistant Companion App's sensor register/update.

## Features

### BLE data paths
1. **Advertisement Parsing** — Decodes raw passive scan advertisements into Home Assistant sensors.
2. **OBD (ELM327) Polling** — Polls BLE OBD adapters like vLinker. Compatible with the preset/formula model of ESPHome [`ble_elm327`](https://github.com/eigger/espcomponents/tree/master/components/ble_elm327).

   | App (Sensors tab) | Home Assistant |
   |:---:|:---:|
   | ![OBD device in HassBle app](docs/screenshots/obd-app.png) | ![OBD entities in Home Assistant](docs/screenshots/obd-home-assistant.png) |
   | Bind ELM327 adapter, enable PIDs, auto-connect | Native sensors (fuel, odometer, battery, …) via ws_bridge |

3. **GATT notify + Bi-directional Control** — Receives data from push-based BLE devices and allows bi-directional control from Home Assistant to BLE devices via switch/number controls.

### App UI (three tabs)
| Tab | Purpose |
|-----|---------|
| **Gateway** | HA URL, OAuth or long-lived token, start/stop gateway, battery & scan settings. Shows a **readiness banner** when HA/Git/sensors are not ready. |
| **Sensors** | Git repo (`owner/repo` + branch), device list, sensor toggles, bind/connect. **Import template**, **Add OBD**, **Add BLE** (wizard), **Export YAML**. |
| **Logs** | Live event log (LINK/TX/RX/NOTIF/ADV), filter, copy, save/share. Tap MAC to filter or jump to Sensors tab. |

### Local configuration workflow
- **Device config**: Import `config.yaml` in the Sensors tab. HassBle validates it and stores it encrypted in private app storage. The app has no remote device-config loader or download cache.
- **Templates**: `templates.yaml` is bundled inside the app and is available offline from the Sensors tab.
- **Local draft devices**: Add OBD/BLE/template in the app → stored locally → **Export YAML** for backup or migration → import the YAML back into HassBle when needed.

## Repository Structure

```
app/                        Android App (Kotlin/Compose)
app/src/main/assets/        Bundled obd_presets.yaml, templates.yaml (offline fallback)
config.example.yaml         Example device config (advertisement)
templates.example.yaml      Example templates for Git repos
docs/DESIGN.md              Architecture & UX flow
docs/PROTOCOL.md            App ↔ HA WebSocket Protocol (App perspective)
docs/CONFIG_SCHEMA.md       Local config.yaml schema and bundled templates
```

> **Home Assistant component is in a separate repository**: `ws_bridge` (Generic WebSocket Bridge) is maintained at [hass-ws-bridge](https://github.com/eigger/hass-ws-bridge). The protocol specification is also hosted there in `PROTOCOL.md`.

## Quick Start

1. **Home Assistant**: Install `ws_bridge` via HACS or manually from [hass-ws-bridge](https://github.com/eigger/hass-ws-bridge) → Add integration "WebSocket Bridge" (no configuration needed).

2. **App — Gateway tab**
   - Enter **HA URL**.
   - Sign in with **HA OAuth** or paste a **long-lived access token**.
   - Fix any items shown in the readiness banner (red = blocking, orange = advisory).

3. **App — Sensors tab**
   - Import your local `config.yaml`; HassBle validates it and stores an encrypted copy on the phone.
   - **Enable sensors** on each device.
   - Optional: import a bundled template or add OBD/BLE devices. Export YAML to back up the combined configuration.

4. **App — Gateway tab**
   - Tap **Start Gateway**. The app runs as a foreground service with a persistent notification.

5. **Debugging**: Open the **Logs** tab while the gateway is running. Filter by MAC or message; long-press a MAC to search in Sensors.

No MQTT broker is required.

## Automation (Tasker)

Automation apps such as Tasker can control the gateway. This is **off by default**: enable **Settings > Allow automation apps (Tasker)** in the app first, otherwise every request is ignored (a warning is written to the Logs tab). Requests never carry Home Assistant credentials; the gateway always uses the settings saved in the app.

### Tasker plugin

In Tasker, add an action with **Action > Plugin > HassBle** and tap the configuration button. Pick a command from the dropdown:

- **Start gateway** / **Stop gateway**
- **Set scan mode**: Power Saving, Balanced or High Performance
- **Poll device**: pick a GATT/OBD device from your loaded config (or type its id) and optionally tick **Stop gateway after poll**

The configuration screen also offers a button to turn on **Allow automation apps** if it is still off.

Turn on **Wait for completion** in the Tasker action so the task continues only when the work is done: **Start gateway** completes once the gateway is ready (up to 15 s), and **Poll device** completes when the read has finished (up to 90 s). If the gateway is still starting when a poll arrives, HassBle waits up to 15 s for it instead of rejecting the poll. A failure (for example the system blocks the background start) sets Tasker's error flag, and the plugin returns `%hb_result` (and `%errmsg` on failure).

### Raw intents (other apps)

Any app can also send broadcast intents directly. The same wait-for-gateway behaviour applies to `POLL_DEVICE`.

| Action | Extras | Effect |
|--------|--------|--------|
| `dev.eigger.hassble.action.START_GATEWAY` | none | Start the gateway with the saved settings. |
| `dev.eigger.hassble.action.STOP_GATEWAY` | none | Stop the gateway (this also stops BLE scanning). |
| `dev.eigger.hassble.action.SET_SCAN_MODE` | `mode` (String): `LOW_POWER`, `BALANCED`, `LOW_LATENCY` (case-insensitive; aliases `power_saving`, `high_performance`) | Save the BLE scan mode. Applied live if the gateway is running, and kept across restarts. |
| `dev.eigger.hassble.action.POLL_DEVICE` | `device_id` (String, required); `stop_after` (boolean, default `false`) | Connect to / read one GATT or OBD device right now (poll-type GATT devices read immediately). With `stop_after=true` the gateway stops once the read finishes or after 60 s, whichever comes first. Ignored if the gateway is neither running nor starting (if it is still starting, HassBle waits up to 15 s for it). |

**Tasker "Send Intent" example** (Action > System > Send Intent):

- Action: `dev.eigger.hassble.action.SET_SCAN_MODE`
- Cat: `None`
- Extra: `mode:LOW_LATENCY`
- Package: `dev.eigger.hassble`
- Target: `Broadcast Receiver`

The **Package** must be set: Android drops implicit broadcasts to manifest receivers, so the intent has to name the app. The same works with `adb shell am broadcast -a dev.eigger.hassble.action.START_GATEWAY -p dev.eigger.hassble`.

**Example: car audio** (works with the plugin actions or the raw intents). Profile "Bluetooth Connected: Car Audio" > enter task: `START_GATEWAY`, then `SET_SCAN_MODE` with `BALANCED`. Exit task: `POLL_DEVICE` for your car/OBD device with `stop_after` enabled, which reads the device once and then stops the gateway by itself (no separate `STOP_GATEWAY` needed).

**Background start requirements.** Starting the foreground service from a background broadcast only works if HassBle is exempt from battery optimization (set it to Unrestricted / Don't optimize); BLE scanning in the background also needs location set to "Allow all the time". If the system blocks the start, the Logs tab shows a message saying the exemption is required.

## Status

Core BLE paths (advertisement, GATT notify, OBD), encrypted local YAML configuration, bundled templates, sensor selection, value filtering, OAuth, local draft devices, YAML export, and background service are implemented.

Planned / partial: mDNS HA discovery, bulk GATT bind by service UUID.

## License

This project is licensed under the MIT License. See the [LICENSE](LICENSE) file for details.
