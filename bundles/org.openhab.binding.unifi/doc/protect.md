# UniFi Protect Binding

This binding integrates Ubiquiti UniFi Protect into openHAB.
It connects to your Protect NVR/CloudKey/UNVR and provides live events and configurable settings for Cameras, Floodlights, Sensors, Doorlocks, and Chimes.

It primarily uses the Private API for device control and monitoring, with the official Protect Integration API (Public API) used for real-time event streaming, WebRTC/RTSPS streams, and talkback sessions.
The binding automatically manages API authentication, including auto-creation of API keys when needed.

> **Thing IDs.** Newly discovered or created Protect things use the `unifi:` binding ID (e.g. `unifi:nvr`, `unifi:camera`). Things created with an earlier release keep their legacy `unifiprotect:` IDs and continue to work unchanged.

## Features

- Supports multiple Protect devices (Cameras, Doorbells, Floodlights, Sensors)
- Has granular triggers and channels for realtime motion events including AI object detection, audio, and line crossing events.
- Uses websockets for realtime updates without polling
- Supports [WebRTC streaming](#real-time-media) for cameras with very low server CPU overhead
- Supports [2-way audio](#talkback-support-2-way-audio) for cameras that support it
- Uses STUN for external access to cameras when outside your local network (e.g. when using the openHAB cloud service)
- Provides general purpose image snapshot API endpoints for cameras

## Native Binaries

- Uses [go2rtc](https://github.com/AlexxIT/go2rtc) and [FFmpeg](https://ffmpeg.org/) for WebRTC playback and publishing.
- The binding will automatically download and extract the binaries if they are not present on linux, mac, windows and freeBSD.
- By default the binding will first try and find the binaries on the system PATH before downloading them.
- If your platform is not supported, or downloading the binaries is not possible, install the binaries manually and ensure they are on the system PATH.

See [Binding Configuration](#binding-configuration) to enable/disable downloading the binaries.

## Supported Things

- `nvr` (Bridge): The Protect NVR/CloudKey/UNVR.
  Required to discover and manage child devices. Provides NVR monitoring channels.
- `camera`: A Protect camera.
  Channels are added dynamically based on device capabilities (mic, HDR, smart detection, PTZ, etc.).
- `light`: A Protect Floodlight.
- `sensor` supports contact, environmental, motion, glass break and smoke or CO devices.
- `siren`, `linkstation` and `radio` report status for sirens, stations and radio bridges.
- `armprofile` exposes a profile on an external alarm manager.
- `viewer` supports the Intercom Viewer.
- `doorlock`: A Protect Smart Doorlock.
- `chime`: A Protect Chime device.

> **Bridge hierarchy.** The `unifi:nvr` bridge is a **child of the shared `unifi:controller` bridge** from the parent `org.openhab.binding.unifi` binding.
> The NVR thing itself does not carry `hostname` / `username` / `password` — host and credentials come from the parent controller bridge.
> If you are upgrading from an earlier version of the UniFi Protect Binding, see the [UniFi binding README — Upgrading from earlier UniFi bindings](../org.openhab.binding.unifi/README.md#upgrading-from-earlier-unifi-bindings) section for the reparenting steps.

## Discovery

- First create a `unifi:controller` bridge from the parent UniFi binding pointing at your UniFi console with a local user account.
- Then add an `nvr` bridge as a child of that controller bridge.
No host/username/password is needed on the NVR itself — they are inherited from the parent.
- The binding automatically creates a Public API key (named `openHAB-<thing-id>`) on first connection if no `token` is provided.
- Once the NVR is ONLINE, Cameras, Floodlights, Sensors, Doorlocks, and Chimes are discovered automatically and appear in the Inbox.
- Approve discovered things to add them to your system.
  Manual creation is also possible using `deviceId`.

## Binding Configuration

| Name             | Type    | Description                                                                                                                                                                                                                                                              | Required |
| ---------------- | ------- | ------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------ | -------- |
| downloadBinaries | boolean | Download binaries if they are not on the system PATH. This setting controls whether the binding should download the native binaries if they are not found. By default, the binding will download the binaries if they are not on the system PATH for supported platforms | yes      |
| useStun          | boolean | Use STUN for external IP discovery. This will allow camera streams to work behind NATs when outside your local network (e.g. when using the openHAB cloud service) and is enabled by default.                                                                            | yes      |

Note: Enabling STUN will incur an approximately 5-second delay delivering the stream to clients as it discovers your external IP and pins a port on your router for streams. If you are not using the openHAB cloud service with cameras, disabling STUN will allow for near-instant stream starts (video will start within a second of loading) on your local network or over a VPN.

## Thing Configuration

### NVR (Bridge) `nvr`

The `nvr` bridge is a child of the `unifi:controller` bridge.
Host, port, username, and password come from the parent controller bridge — the NVR itself only carries Protect-specific settings.

| Name  | Type | Description                                   | Default | Required | Advanced |
| ----- | ---- | --------------------------------------------- | ------- | -------- | -------- |
| token | text | Public API token. Auto-created if left blank. | N/A     | no       | yes      |

**Authentication:**

The parent `unifi:controller` bridge handles console authentication — you configure the local user once on the controller bridge, and the Protect binding reuses that session.

- **API Key (Token)**: If not provided, the binding automatically creates an API key named `openHAB-<thing-id>` for the Public API on first connection.
  The key is stored in the thing configuration and reused on restarts.

**Manual API Key Creation** (optional):

If you prefer to manually create an API key:

1. In the UniFi Protect UI, go to Settings → Control Plane → Integrations and create an API token.
1. Copy the token and paste it into the `token` field in the NVR bridge configuration.

<img src="keys.png" width="600" alt="Protect API key creation">

### `camera` Configuration

| Name         | Type    | Description                            | Required |
| ------------ | ------- | -------------------------------------- | -------- |
| deviceId     | text    | Unique device identifier of the camera | yes      |
| enableWebRTC | boolean | Enable WebRTC streaming                | yes      |

When WebRTC is enabled, the camera will be able to stream through openHAB using WebRTC.
You can disable WebRTC by setting `enableWebRTC` to `false`.

### `light` Configuration

| Name     | Type | Description                                | Required |
| -------- | ---- | ------------------------------------------ | -------- |
| deviceId | text | Unique device identifier of the floodlight | yes      |

### `sensor` Configuration

| Name     | Type | Description                            | Required |
| -------- | ---- | -------------------------------------- | -------- |
| deviceId | text | Unique device identifier of the sensor | yes      |
| allowTamperAcknowledgement | boolean | Allow guarded acknowledgement of eligible intrusion events. Defaults to false. | no |

### `doorlock` Configuration

| Name     | Type | Description                              | Required |
| -------- | ---- | ---------------------------------------- | -------- |
| deviceId | text | Unique device identifier of the doorlock | yes      |

### `chime` Configuration

| Name     | Type | Description                           | Required |
| -------- | ---- | ------------------------------------- | -------- |
| deviceId | text | Unique device identifier of the chime | yes      |

## Channels

Below are the channels exposed by each thing type.
Some camera channels are created dynamically depending on device capabilities.

### `nvr` Bridge Channels

The NVR bridge provides comprehensive monitoring channels for system health, storage, and configuration.

| Channel ID                    | Item Type            | RW  | Description                    | Advanced |
| ----------------------------- | -------------------- | --- | ------------------------------ | -------- |
| storage-total                 | Number:DataAmount    | R   | Total storage capacity         | false    |
| storage-used                  | Number:DataAmount    | R   | Used storage                   | false    |
| storage-available             | Number:DataAmount    | R   | Available storage              | false    |
| storage-utilization           | Number:Dimensionless | R   | Storage utilization percentage | false    |
| recording-retention           | Number:Time          | R   | Recording retention duration   | false    |
| nvr-storage-device-healthy    | Switch               | R   | All storage devices healthy    | false    |
| nvr-camera-utilization        | Number               | R   | Camera capacity utilization    | true     |
| nvr-recording-mode            | String               | R   | Global camera recording mode   | true     |
| nvr-recording-disabled        | Switch               | R   | Recording globally disabled    | true     |
| nvr-recording-motion-only     | Switch               | R   | Recording motion only          | true     |
| nvr-is-away                   | Switch               | R   | NVR away mode status           | true     |
| nvr-geofencing-enabled        | Switch               | R   | Geofencing enabled             | true     |
| nvr-smart-detection-available | Switch               | R   | Smart detection available      | true     |
| nvr-insights-enabled          | Switch               | R   | Insights enabled               | true     |
| nvr-can-auto-update           | Switch               | R   | Can auto-update                | true     |
| nvr-last-update-at            | DateTime             | R   | Last update timestamp          | true     |
| nvr-protect-updatable         | Switch               | R   | Protect is updatable           | true     |

### `camera` Channels

- The following are dynamically created depending on the supported features.
- Advanced channels are hidden by default in the MainUI, select "Show Advanced" to see them.

#### Basic Control & Settings

| Channel ID         | Item Type | RW  | Description                                            | Advanced |
| ------------------ | --------- | --- | ------------------------------------------------------ | -------- |
| mic-volume         | Dimmer    | RW  | Microphone volume (0-100)                              | true     |
| video-mode         | String    | RW  | Camera video mode (`default`, `highFps`, `sport`, ...) | true     |
| hdr-type           | String    | RW  | HDR mode (`auto`, `on`, `off`)                         | true     |
| osd-name           | Switch    | RW  | Show name on OSD                                       | true     |
| osd-date           | Switch    | RW  | Show date on OSD                                       | true     |
| osd-logo           | Switch    | RW  | Show logo on OSD                                       | true     |
| led-enabled        | Switch    | RW  | Enable/disable camera status LED                       | true     |
| active-patrol-slot | Number    | RW  | Active PTZ patrol slot (set 0 to stop)                 | false    |

#### Streaming URLs

| Channel ID         | Item Type | RW  | Description                           | Advanced |
| ------------------ | --------- | --- | ------------------------------------- | -------- |
| webrtc-url-high    | String    | R   | WebRTC stream URL for high quality    | true     |
| webrtc-url-medium  | String    | R   | WebRTC stream URL for medium quality  | true     |
| webrtc-url-low     | String    | R   | WebRTC stream URL for low quality     | true     |
| webrtc-url-package | String    | R   | WebRTC stream URL for package quality | true     |
| rtsp-url-high      | String    | R   | RTSP stream URL for high quality      | true     |
| rtsp-url-medium    | String    | R   | RTSP stream URL for medium quality    | true     |
| rtsp-url-low       | String    | R   | RTSP stream URL for low quality       | true     |
| rtsp-url-package   | String    | R   | RTSP stream URL for package quality   | true     |

#### Snapshots & Images

| Channel ID                   | Item Type | RW  | Description                                        | Advanced |
| ---------------------------- | --------- | --- | -------------------------------------------------- | -------- |
| snapshot                     | Image     | R   | Snapshot image. Send a `REFRESH` command to update | false    |
| snapshot-url                 | String    | R   | Snapshot image URL                                 | false    |
| motion-snapshot              | Image     | R   | Snapshot captured around motion event              | false    |
| smart-detect-audio-snapshot  | Image     | R   | Snapshot captured around smart audio detection     | false    |
| smart-detect-zone-snapshot   | Image     | R   | Snapshot captured around smart zone detection      | false    |
| smart-detect-line-snapshot   | Image     | R   | Snapshot captured around smart line detection      | false    |
| smart-detect-loiter-snapshot | Image     | R   | Snapshot captured around smart loiter detection    | false    |
| motion-thumbnail             | Image     | R   | Motion event thumbnail image                       | false    |
| motion-heatmap               | Image     | R   | Motion event heatmap image                         | false    |

#### Motion & Detection

| Channel ID                  | Item Type | RW  | Description                                     | Advanced |
| --------------------------- | --------- | --- | ----------------------------------------------- | -------- |
| motion-contact              | Contact   | R   | Motion state (OPEN = motion detected)           | false    |
| smart-detect-audio-contact  | Contact   | R   | Smart audio detection active state              | false    |
| smart-detect-zone-contact   | Contact   | R   | Smart zone detection active state               | false    |
| smart-detect-line-contact   | Contact   | R   | Smart line detection active state               | false    |
| smart-detect-loiter-contact | Contact   | R   | Smart loiter detection active state             | false    |
| is-motion-detected          | Switch    | R   | Motion currently detected                       | false    |
| last-motion                 | DateTime  | R   | Timestamp of last motion                        | true     |
| last-smart-detect           | DateTime  | R   | Timestamp of last smart detection               | false    |
| last-smart-detect-types     | String    | R   | Types of last smart detection (comma-separated) | false    |

#### Doorbell

| Channel ID                             | Item Type   | RW  | Description                                | Advanced |
| -------------------------------------- | ----------- | --- | ------------------------------------------ | -------- |
| doorbell-default-message               | String      | RW  | Default doorbell LCD message text          | false    |
| doorbell-default-message-reset-timeout | Number:Time | RW  | Default doorbell LCD message reset timeout | true     |
| doorbell-ring-volume                   | Dimmer      | RW  | Doorbell ring volume (0-100)               | true     |
| doorbell-chime-duration                | Number:Time | RW  | Doorbell chime duration                    | true     |
| lcd-message                            | String      | R   | Current LCD message text                   | false    |
| is-ringing                             | Switch      | R   | Doorbell is currently ringing              | false    |
| last-ring                              | DateTime    | R   | Timestamp of last doorbell ring            | true     |
| ring-contact                           | Contact     | R   | Ring state (OPEN = ring detected)          | false    |
| ring-snapshot                          | Image       | R   | Snapshot captured around ring event        | false    |

#### Device Status & Health

| Channel ID                        | Item Type               | RW  | Description                       | Advanced |
| --------------------------------- | ----------------------- | --- | --------------------------------- | -------- |
| is-connected                      | Switch                  | R   | Camera is connected               | false    |
| is-dark                           | Switch                  | R   | Scene is currently dark           | false    |
| is-recording                      | Switch                  | R   | Camera is currently recording     | false    |
| is-smart-detected                 | Switch                  | R   | Smart detection currently active  | false    |
| is-live-heatmap-enabled           | Switch                  | R   | Live heatmap enabled              | true     |
| video-reconfiguration-in-progress | Switch                  | R   | Video reconfiguration in progress | true     |
| device-state                      | String                  | R   | Device operational state          | true     |
| device-uptime                     | Number:Time             | R   | Device uptime                     | true     |
| uptime-started                    | DateTime                | R   | Device up since timestamp         | true     |
| connected-since                   | DateTime                | R   | Connected since timestamp         | true     |
| last-seen                         | DateTime                | R   | Last seen timestamp               | true     |
| last-smart                        | DateTime                | R   | Last smart detection timestamp    | true     |
| connection-host                   | String                  | R   | Connection host address           | true     |
| last-disconnect                   | DateTime                | R   | Last disconnect timestamp         | true     |
| connection-state                  | String                  | R   | Connection state                  | true     |
| state                             | String                  | R   | Device state                      | true     |
| wired-connection-state            | String                  | R   | Wired connection state            | true     |
| physical-connection-rate          | Number:DataTransferRate | R   | Physical connection rate          | true     |

#### Network & WiFi

| Channel ID                 | Item Type            | RW  | Description                    | Advanced |
| -------------------------- | -------------------- | --- | ------------------------------ | -------- |
| phy-rate                   | Number               | R   | Physical connection rate       | true     |
| is-probing-for-wifi        | Switch               | R   | Probing for WiFi               | true     |
| is-poor-network            | Switch               | R   | Network quality is poor        | true     |
| is-wireless-uplink-enabled | Switch               | R   | Wireless uplink enabled        | true     |
| ap-mac                     | String               | R   | Access point MAC address       | true     |
| wifi-channel               | Number               | R   | WiFi channel number            | true     |
| wifi-frequency             | Number:Frequency     | R   | WiFi frequency                 | true     |
| wifi-signal-quality        | Number:Dimensionless | R   | WiFi signal quality percentage | true     |
| wifi-signal-strength       | Number:Power         | R   | WiFi signal strength (dBm)     | true     |

#### Storage & Recording

| Channel ID   | Item Type               | RW  | Description                 | Advanced |
| ------------ | ----------------------- | --- | --------------------------- | -------- |
| storage-used | Number:DataAmount       | R   | Storage used by this camera | false    |
| storage-rate | Number:DataTransferRate | R   | Recording storage rate      | true     |

#### Power & Battery

| Channel ID          | Item Type                | RW  | Description               | Advanced |
| ------------------- | ------------------------ | --- | ------------------------- | -------- |
| voltage             | Number:ElectricPotential | R   | Input voltage             | true     |
| battery-percentage  | Number:Dimensionless     | R   | Battery charge percentage | false    |
| battery-is-charging | Switch                   | R   | Battery is charging       | false    |
| battery-sleep-state | String                   | R   | Battery sleep state       | true     |

#### Recording & Detection Settings

| Channel ID               | Item Type | RW  | Description                                   | Advanced |
| ------------------------ | --------- | --- | --------------------------------------------- | -------- |
| recording-mode           | String    | RW  | Recording mode                                | true     |
| motion-detection-enabled | Switch    | RW  | Enable/disable motion detection               | true     |
| use-global-settings      | Switch    | RW  | Use NVR global settings instead of per-camera | true     |
| ir-mode                  | String    | RW  | IR LED mode                                   | true     |
| hdr-enabled              | Switch    | RW  | Enable HDR mode                               | true     |
| high-fps-enabled         | Switch    | RW  | Enable high frame rate mode                   | true     |
| mic-enabled              | Switch    | RW  | Enable/disable microphone                     | true     |
| camera-speaker-volume    | Dimmer    | RW  | Speaker volume (0-100)                        | true     |
| camera-zoom-level        | Dimmer    | RW  | Optical zoom level (0-100)                    | false    |
| camera-wdr-level         | Number    | RW  | Wide dynamic range level (0-3)                | true     |
| device-reboot            | Switch    | W   | Reboot device (send ON command)               | true     |

#### Smart Detection Controls

| Channel ID                         | Item Type | RW  | Description                    | Advanced |
| ---------------------------------- | --------- | --- | ------------------------------ | -------- |
| smart-detect-person-enabled        | Switch    | RW  | Enable person detection        | true     |
| smart-detect-vehicle-enabled       | Switch    | RW  | Enable vehicle detection       | true     |
| smart-detect-face-enabled          | Switch    | RW  | Enable face detection          | true     |
| smart-detect-license-plate-enabled | Switch    | RW  | Enable license plate detection | true     |
| smart-detect-package-enabled       | Switch    | RW  | Enable package detection       | true     |
| smart-detect-animal-enabled        | Switch    | RW  | Enable animal detection        | true     |

#### PTZ Controls

| Channel ID        | Item Type | RW  | Description                                          | Advanced |
| ----------------- | --------- | --- | ---------------------------------------------------- | -------- |
| ptz-relative-pan  | Number    | RW  | Relative pan (negative = left, positive = right)     | false    |
| ptz-relative-tilt | Number    | RW  | Relative tilt (negative = down, positive = up)       | false    |
| ptz-relative-zoom | Number    | RW  | Relative zoom (negative = out, positive = in)        | false    |
| ptz-center        | String    | W   | Center on coordinates (format: `x,y,z` where 0-1000) | false    |
| ptz-set-home      | Switch    | W   | Set home position to current (send ON)               | true     |
| ptz-create-preset | String    | W   | Create preset at current position (`slot,name`)      | true     |
| ptz-delete-preset | Number    | W   | Delete preset by slot number                         | true     |

Trigger channels (for rules):

- Triggers Channels are hidden by default in the MainUI, select "Show Advanced" to see them.

| Trigger Channel ID         | Payload (if any)                                                                                                                      | Description                             |
| -------------------------- | ------------------------------------------------------------------------------------------------------------------------------------- | --------------------------------------- |
| ring                       | `PRESSED`, `RELEASED`                                                                                                                 | Doorbell ring event                     |
| motion-start               | none                                                                                                                                  | Motion started                          |
| motion-update              | none                                                                                                                                  | Motion updated (debounced update event) |
| smart-detect-audio-start   | `alrmSmoke`, `alrmCmonx`, `alrmSiren`, `alrmBabyCry`, `alrmSpeak`, `alrmBark`, `alrmBurglar`, `alrmCarHorn`, `alrmGlassBreak`, `none` | Smart audio detection started           |
| smart-detect-audio-update  | `alrmSmoke`, `alrmCmonx`, `alrmSiren`, `alrmBabyCry`, `alrmSpeak`, `alrmBark`, `alrmBurglar`, `alrmCarHorn`, `alrmGlassBreak`, `none` | Smart audio detection updated           |
| smart-detect-zone-start    | `person`, `vehicle`, `package`, `licensePlate`, `face`, `animal`, `none`                                                              | Zone smart detection started            |
| smart-detect-zone-update   | `person`, `vehicle`, `package`, `licensePlate`, `face`, `animal`, `none`                                                              | Zone smart detection updated            |
| smart-detect-line-start    | `person`, `vehicle`, `package`, `licensePlate`, `face`, `animal`, `none`                                                              | Line smart detection started            |
| smart-detect-line-update   | `person`, `vehicle`, `package`, `licensePlate`, `face`, `animal`, `none`                                                              | Line smart detection updated            |
| smart-detect-loiter-start  | `person`, `vehicle`, `package`, `licensePlate`, `face`, `animal`, `none`                                                              | Loiter smart detection started          |
| smart-detect-loiter-update | `person`, `vehicle`, `package`, `licensePlate`, `face`, `animal`, `none`                                                              | Loiter smart detection updated          |

#### Snapshot Channels

Snapshot channels can be configured to take a snapshot before or after the trigger event or item state change.
By default, a snapshot is taken before the trigger event fires or item state updates so its immediately available for use in rules.
This however can cause a slight delay in the rule execution if the snapshot itself is delayed.
The order in which the snapshot is taken can be configured via the snapshot channel configuration through textual files or the MainUI.
To take a snapshot after the event trigger fires or item state updates, you can set the sequence to "after".
If you do not want to take a snapshot on a trigger event or item state update, you can set the sequence to "none".

#### Motion Contact Channels

Motion contact channels are configured to latch/close after a defined delay after a motion event.
By default, the contact is considered latched/closed after 5 seconds of no motion events.
This delay can be configured via the contact channel configuration through textual files or the MainUI.

### Floodlight (`light`)

| Channel ID          | Item Type            | RW  | Description                                | Advanced |
| ------------------- | -------------------- | --- | ------------------------------------------ | -------- |
| light               | Switch               | RW  | Main floodlight on/off (forces light)      | false    |
| is-dark             | Switch               | R   | Scene is currently dark                    | false    |
| pir-motion          | Trigger              | -   | PIR motion event                           | false    |
| last-motion         | DateTime             | R   | Timestamp of last motion                   | true     |
| light-mode          | String               | RW  | Light mode (`always`, `motion`, `off`)     | true     |
| enable-at           | String               | RW  | When mode is relevant (`fulltime`, `dark`) | true     |
| indicator-enabled   | Switch               | RW  | Status LED indicator on floodlight         | true     |
| pir-duration        | Number:Time          | RW  | How long the light stays on after motion   | true     |
| pir-sensitivity     | Number:Dimensionless | RW  | PIR motion sensitivity (0-100)             | true     |
| led-level           | Number               | RW  | LED brightness level (1-6)                 | true     |
| light-mode-advanced | String               | RW  | Advanced light mode settings               | true     |
| device-reboot       | Switch               | W   | Reboot device (send ON command)            | true     |

### Sensor (`sensor`)

| Channel ID          | Item Type          | RW  | Description                              | Advanced |
| ------------------- | ------------------ | --- | ---------------------------------------- | -------- |
| battery             | Number             | R   | Battery charge level (%)                 | false    |
| contact             | Contact            | R   | Contact state (OPEN/CLOSED)              | false    |
| temperature         | Number:Temperature | R   | Ambient temperature                      | false    |
| humidity            | Number             | R   | Ambient humidity                         | false    |
| illuminance         | Number:Illuminance | R   | Ambient light (Lux)                      | false    |
| alarm-contact       | Contact            | R   | Smoke/CO alarm contact (OPEN = alarming) | false    |
| water-leak-contact  | Contact            | R   | Water leak contact (OPEN = leak)         | false    |
| tamper-contact      | Contact            | R   | Tamper contact (OPEN = tampering)        | false    |

### Doorlock (`doorlock`)

| Channel ID         | Item Type            | RW  | Description                            | Advanced |
| ------------------ | -------------------- | --- | -------------------------------------- | -------- |
| lock               | Switch               | RW  | Lock control (ON=locked, OFF=unlocked) | false    |
| lock-status        | String               | R   | Current lock status                    | false    |
| calibrate          | Switch               | W   | Calibrate lock (send ON)               | true     |
| auto-close-time    | Number:Time          | RW  | Auto-close time in seconds             | true     |
| battery-percentage | Number:Dimensionless | R   | Battery charge percentage              | false    |

### Chime (`chime`)

| Channel ID   | Item Type | RW  | Description                     | Advanced |
| ------------ | --------- | --- | ------------------------------- | -------- |
| play-chime   | Switch    | W   | Play chime sound (send ON)      | true     |
| play-buzzer  | Switch    | W   | Play buzzer sound (send ON)     | false    |
| volume       | Dimmer    | RW  | Chime volume (0-100)            | false    |
| repeat-times | Number    | RW  | Number of times to repeat sound | true     |

Trigger channels (for rules):

| Trigger Channel ID | Payload (if any)                           | Description          |
| ------------------ | ------------------------------------------ | -------------------- |
| opened             | `door`, `window`, `garage`, `leak`, `none` | Sensor opened        |
| closed             | `door`, `window`, `garage`, `leak`, `none` | Sensor closed        |
| alarm              | `smoke`, `CO` (optional)                   | Smoke/CO alarm event |
| water-leak         | `door`, `window`, `garage`, `leak`, `none` | Water leak detected  |
| tamper             | none                                       | Tampering detected   |

### Alarm Security profiles

Scan the NVR for an `armprofile` Thing per external profile.
This requires an NVR using the external alarm manager and API access to its profiles.
Each Thing is identified by the profile ID in `deviceId` and polls every three seconds.
Profile Things on the same NVR share scheduled reads for up to 1.5 seconds.
Explicit refreshes, pre-command checks and command readbacks always query Protect directly.
Local alarm manager modes use a different API.

| Channel | Item type | Meaning |
| --- | --- | --- |
| state | String | DISARMED, ARMING (exit delay), ARMED, BREACHING (entry delay) or BREACHED |
| armed | Switch | OFF when disarmed, undefined during exit delay and ON while armed, entering or breached |
| linked-alarms | Number | Alarm links reported by this profile |
| has-pin | Switch | Whether a PIN is configured |
| transition-due | String | Optional timestamp for a pending transition |

Commands are disabled by default.
Set `allowCommands=true` only if all clients with item access are trusted to disarm the site.
The armed channel accepts ON and OFF, reads the profile back and never replays failed actions.
Profiles with a PIN or an unknown PIN setting are read-only.
Another active profile prevents switching profiles and an empty profile cannot be armed.
Protect determines how open triggers are treated.
The public API does not report a per-trigger bypass list.

## Real-time Media

If enabled in the binding configuration, openHAB will proxy live media using WebRTC which is compatible with the MainUI video widget.

### Stream URLs

The URL for WebRTC streams can be found in 2 different ways

1. As a property on the Camera Thing (webrtc-url-high, webrtc-url-medium, webrtc-url-low, webrtc-url-package)
1. As an Item linked to a channel on the Camera Thing (webrtc-url-high, webrtc-url-medium, webrtc-url-low, webrtc-url-package)

All of the above URLs are relative to the openHAB instance.

The playback URLs can be used in the MainUI video widget by enabling WebRTC in the advanced settings in the video widget and using an above URL or Item as the source.

An example WebRTC stream URL would be:

`/unifi/media/play/unifi:camera:home:1234567890:high`

Where `unifi:camera:home:1234567890` is the camera's Thing UID and `high` is the quality (high, medium, low, package) if supported by the camera.

You can either use the String URL or select the Item linked to the channel in the MainUI video widget.

<img src="video-card.png" width="600" alt="video widget settings">

It's also highly recommended to use the camera's Snapshot URL property or the Item linked to the `snapshot-url` channel to get the live snapshot image URL which can be used for the poster image option in the MainUI video widget.

An example snapshot image URL would be:

`/unifi/media/image/unifi:camera:home:1234567890`

Where `unifi:camera:home:1234567890` is the camera's Thing UID.
You can append `?quality=high` to the URL to get the a higher quality snapshot image if supported by the camera, but can fail if not supported.
The default quality level is suitable for most use cases, and supported by all cameras.

### Talkback Support (2-way audio)

Some UniFi Protect cameras support "Talkback", which allows you to publish audio back to the camera in a push to talk manner.
If supported, you can enable "Two Way Audio" in the MainUI video widget (along with selecting WebRTC under advanced settings in the video widget) which will display a microphone icon for push to talk functionality.
This is automatically supported by the binding and will be enabled if supported by the camera.

## Full Examples (Textual Configuration)

Replace the IDs with your own thing and item names.

### Things (`.things`)

The Protect NVR is a child of the `unifi:controller` bridge from the parent UniFi binding.
Host and credentials live on the controller bridge; the NVR bridge only carries Protect-specific settings.

```java
Bridge unifi:controller:myConsole "UniFi Console" [ host="192.168.1.10", username="localadmin", password="your_password" ] {
    // Protect NVR — token is optional, auto-created if left blank
    Bridge unifi:nvr myNvr "UniFi Protect NVR" [] {
        Thing camera frontdoor "Front Door Camera" [ deviceId="60546f80e4b0abcd12345678", enableWebRTC=true ]
        Thing light driveway "Driveway Floodlight" [ deviceId="60a1b2c3d4e5f67890123456" ]
        Thing sensor garagedoor "Garage Door Sensor" [ deviceId="60112233445566778899aabb" ]
        Thing doorlock frontdoorlock "Front Door Lock" [ deviceId="60c1d2e3f4a5b67890123456" ]
        Thing chime hallwaychime "Hallway Chime" [ deviceId="60d1e2f3a4b5c67890123456" ]
    }
}
```

### Items (`.items`)

```java
// NVR Monitoring
Number:DataAmount NVR_Storage_Total        "Total Storage [%.0f GB]"            { channel="unifi:nvr:myNvr:storage-total" }
Number:DataAmount NVR_Storage_Used         "Used Storage [%.0f GB]"             { channel="unifi:nvr:myNvr:storage-used" }
Number:DataAmount NVR_Storage_Available    "Available Storage [%.0f GB]"        { channel="unifi:nvr:myNvr:storage-available" }
Number            NVR_Storage_Utilization  "Storage Utilization [%.1f %%]"      { channel="unifi:nvr:myNvr:storage-utilization" }
Switch            NVR_Devices_Healthy      "All Devices Healthy"                { channel="unifi:nvr:myNvr:nvr-storage-device-healthy" }
Number            NVR_Camera_Util          "Camera Utilization [%.0f %%]"       { channel="unifi:nvr:myNvr:nvr-camera-utilization" }
String            NVR_Recording_Mode       "Recording Mode [%s]"                { channel="unifi:nvr:myNvr:nvr-recording-mode" }
Switch            NVR_Away_Mode            "Away Mode"                          { channel="unifi:nvr:myNvr:nvr-is-away" }

// Camera
Dimmer  Cam_Front_MicVolume        "Mic Volume [%d %%]"                 { channel="unifi:camera:myNvr:frontdoor:mic-volume" }
String  Cam_Front_VideoMode        "Video Mode [%s]"                    { channel="unifi:camera:myNvr:frontdoor:video-mode" }
String  Cam_Front_HDR              "HDR [%s]"                           { channel="unifi:camera:myNvr:frontdoor:hdr-type" }
Switch  Cam_Front_OSD_Name         "OSD Name"                           { channel="unifi:camera:myNvr:frontdoor:osd-name" }
Switch  Cam_Front_OSD_Date         "OSD Date"                           { channel="unifi:camera:myNvr:frontdoor:osd-date" }
Switch  Cam_Front_OSD_Logo         "OSD Logo"                           { channel="unifi:camera:myNvr:frontdoor:osd-logo" }
Switch  Cam_Front_LED              "Status LED"                         { channel="unifi:camera:myNvr:frontdoor:led-enabled" }
Number  Cam_Front_PatrolSlot       "PTZ Patrol Slot [%d]"               { channel="unifi:camera:myNvr:frontdoor:active-patrol-slot" }
String  Cam_Front_WebRTC_High      "WebRTC High [%s]"                   { channel="unifi:camera:myNvr:frontdoor:webrtc-url-high" }
Contact Cam_Front_Motion           "Motion [%s]"                        { channel="unifi:camera:myNvr:frontdoor:motion-contact" }
Image   Cam_Front_MotionSnapshot   "Motion Snapshot"                    { channel="unifi:camera:myNvr:frontdoor:motion-snapshot" }
Switch  Cam_Front_Connected        "Camera Connected"                   { channel="unifi:camera:myNvr:frontdoor:is-connected" }
Switch  Cam_Front_IsDark           "Is Dark Outside"                    { channel="unifi:camera:myNvr:frontdoor:is-dark" }
Number  Cam_Front_WiFi_Quality     "WiFi Quality [%.0f %%]"             { channel="unifi:camera:myNvr:frontdoor:wifi-quality" }
DateTime Cam_Front_LastMotion      "Last Motion [%1$ta %1$tR]"          { channel="unifi:camera:myNvr:frontdoor:last-motion" }

// Floodlight
Switch  Light_Driveway_OnOff       "Driveway Light"                     { channel="unifi:light:myNvr:driveway:light" }
Switch  Light_Driveway_IsDark      "Is Dark"                            { channel="unifi:light:myNvr:driveway:is-dark" }
DateTime Light_Driveway_LastMotion "Last Motion [%1$ta %1$tR]"          { channel="unifi:light:myNvr:driveway:last-motion" }
String  Light_Driveway_Mode        "Mode [%s]"                          { channel="unifi:light:myNvr:driveway:light-mode" }
String  Light_Driveway_EnableAt    "Enable At [%s]"                     { channel="unifi:light:myNvr:driveway:enable-at" }
Switch  Light_Driveway_Indicator   "Indicator LED"                      { channel="unifi:light:myNvr:driveway:indicator-enabled" }
Number  Light_Driveway_PIR_Dur     "PIR Duration [%.0f ms]"             { channel="unifi:light:myNvr:driveway:pir-duration" }
Number  Light_Driveway_PIR_Sens    "PIR Sensitivity [%.0f]"             { channel="unifi:light:myNvr:driveway:pir-sensitivity" }
Number  Light_Driveway_LED_Level   "LED Level [%.0f]"                   { channel="unifi:light:myNvr:driveway:led-level" }

// Sensor
Number  Sensor_Garage_Battery      "Battery [%.0f %%]"                  { channel="unifi:sensor:myNvr:garagedoor:battery" }
Contact Sensor_Garage_Contact      "Contact [%s]"                       { channel="unifi:sensor:myNvr:garagedoor:contact" }
Number:Temperature Sensor_Garage_T "Temperature [%.1f %unit%]"          { channel="unifi:sensor:myNvr:garagedoor:temperature" }
Number  Sensor_Garage_Humidity     "Humidity [%.0f %%]"                 { channel="unifi:sensor:myNvr:garagedoor:humidity" }
Number:Illuminance Sensor_Garage_L "Illuminance [%.0f lx]"              { channel="unifi:sensor:myNvr:garagedoor:illuminance" }
Contact Sensor_Garage_Alarm        "Alarm [%s]"                         { channel="unifi:sensor:myNvr:garagedoor:alarm-contact" }
Contact Sensor_Garage_Leak         "Leak [%s]"                          { channel="unifi:sensor:myNvr:garagedoor:water-leak-contact" }
Contact Sensor_Garage_Tamper       "Tamper [%s]"                        { channel="unifi:sensor:myNvr:garagedoor:tamper-contact" }

// Doorlock
Switch  Lock_Front_Lock            "Front Door Lock"                    { channel="unifi:doorlock:myNvr:frontdoorlock:lock" }
String  Lock_Front_Status          "Lock Status [%s]"                   { channel="unifi:doorlock:myNvr:frontdoorlock:lock-status" }
Number:Time Lock_Front_AutoClose   "Auto-Close Time [%.0f s]"           { channel="unifi:doorlock:myNvr:frontdoorlock:auto-close-time" }
Number  Lock_Front_Battery         "Battery [%.0f %%]"                  { channel="unifi:doorlock:myNvr:frontdoorlock:battery-percentage" }

// Chime
Dimmer  Chime_Hallway_Volume       "Chime Volume [%d %%]"               { channel="unifi:chime:myNvr:hallwaychime:volume" }
Number  Chime_Hallway_Repeat       "Repeat Times [%.0f]"                { channel="unifi:chime:myNvr:hallwaychime:repeat-times" }
```

### Sitemap (`.sitemap`)

```perl
sitemap home label="Home" {
    Frame label="Front Door Camera" {
        Text item=Cam_Front_Motion
        Image item=Cam_Front_MotionSnapshot
    }
    Frame label="Driveway Floodlight" {
        Switch item=Light_Driveway_OnOff
        Text item=Light_Driveway_IsDark
        Text item=Light_Driveway_LastMotion
        Selection item=Light_Driveway_Mode mappings=[always="Always", motion="Motion", off="Off"]
        Selection item=Light_Driveway_EnableAt mappings=[fulltime="Full time", dark="Dark"]
        Setpoint item=Light_Driveway_PIR_Sens minValue=0 maxValue=100 step=1
        Setpoint item=Light_Driveway_LED_Level minValue=1 maxValue=6 step=1
    }
    Frame label="Garage Sensor" {
        Text item=Sensor_Garage_Contact
        Text item=Sensor_Garage_T
        Text item=Sensor_Garage_Humidity
        Text item=Sensor_Garage_L
        Text item=Sensor_Garage_Battery
    }
}
```

### Rules

Examples showing trigger channels.

```java
// Camera motion start/update
rule "Front door motion alert"
when
    Channel "unifi:camera:myNvr:frontdoor:motion-start" triggered
then
    logInfo("protect", "Front door motion started")
end

rule "Front door motion update"
when
    Channel "unifi:camera:myNvr:frontdoor:motion-update" triggered
then
    logInfo("protect", "Front door motion update")
end

// Camera smart detection with payload
rule "Front door smart zone detect"
when
    Channel "unifi:camera:myNvr:frontdoor:smart-detect-zone-start" triggered
then
    // Access payload from the trigger channel event (person, vehicle, package, licensePlate, face, animal, none)
    val String payload = receivedEvent.getEvent()
    logInfo("protect", "Smart zone detection started: {}", payload)
end

rule "Front door smart zone update"
when
    Channel "unifi:camera:myNvr:frontdoor:smart-detect-zone-update" triggered
then
    val String payload = receivedEvent.getEvent()
    logInfo("protect", "Smart zone detection updated: {}", payload)
end

// Camera smart audio detect with payload
rule "Front door smart audio detect"
when
    Channel "unifi:camera:myNvr:frontdoor:smart-audio-detect-start" triggered
then
    val String payload = receivedEvent.getEvent() // alrmSmoke, alrmCmonx, alrmSiren, alrmBabyCry, alrmSpeak, alrmBark, alrmBurglar, alrmCarHorn, alrmGlassBreak, none
    logInfo("protect", "Smart audio detected: {}", payload)
end

rule "Front door smart audio update"
when
    Channel "unifi:camera:myNvr:frontdoor:smart-audio-detect-update" triggered
then
    val String payload = receivedEvent.getEvent()
    logInfo("protect", "Smart audio detection updated: {}", payload)
end

// Camera doorbell ring with payload filtering
rule "Front doorbell pressed"
when
    Channel "unifi:camera:myNvr:frontdoor:ring" triggered PRESSED
then
    logInfo("protect", "Doorbell pressed")
end

// Or handle any ring payload generically
rule "Front doorbell ring generic"
when
    Channel "unifi:camera:myNvr:frontdoor:ring" triggered
then
    val String payload = receivedEvent.getEvent() // PRESSED, RELEASED
    logInfo("protect", "Doorbell ring event: {}", payload)
end

// Floodlight PIR motion trigger
rule "Driveway PIR motion"
when
    Channel "unifi:light:myNvr:driveway:pir-motion" triggered
then
    logInfo("protect", "Driveway PIR motion")
    // Optionally turn on the light for a bit
    sendCommand(Light_Driveway_OnOff, ON)
    createTimer(now.plusSeconds(30), [ sendCommand(Light_Driveway_OnOff, OFF) ])
end

// Sensor opened/closed with payload
rule "Garage sensor opened"
when
    Channel "unifi:sensor:myNvr:garagedoor:opened" triggered
then
    val String payload = receivedEvent.getEvent() // door, window, garage, leak, none
    logInfo("protect", "Garage sensor opened: {}", payload)
end

rule "Garage sensor closed"
when
    Channel "unifi:sensor:myNvr:garagedoor:closed" triggered
then
    val String payload = receivedEvent.getEvent() // door, window, garage, leak, none
    logInfo("protect", "Garage sensor closed: {}", payload)
end

// Sensor water leak
rule "Garage water leak"
when
    Channel "unifi:sensor:myNvr:garagedoor:water-leak" triggered
then
    val String payload = receivedEvent.getEvent() // door, window, garage, leak, none
    logWarn("protect", "Water leak detected by garage sensor: {}", payload)
end
```

## Tips and Tricks

### Main UI Widgets

It can be helpful to display a live preview of multiple cameras in the MainUI using low quality streams, much like the UniFi Protect app, where clicking on a camera preview opens a higher quality version in a popup.
The following widget creates a preview card for a camera, muting the audio and will open another widget or page when clicked anywhere on the card.
Use the "low" quality stream for this preview widget, and the "high" quality stream for the popup, such as a dedicated page with a single video widget for the camera.
A modest server can support dozens of simultaneous streams for MainUI clients with many camera views in a single page.

```yaml
uid: unifi-webrtc-video-preview
tags: []
props:
  parameters:
    - description: Thing UID
      label: Thing UID
      name: thingUid
      required: true
      type: TEXT
  parameterGroups:
    - name: clickAction
      context: action
      label: Click Action
component: f7-card
config: {}
slots:
  default:
    - component: oh-video
      config:
        hideControls: true
        playerType: webrtc
        posterURL: ='/unifi/media/image/' + props.thingUid + '?quality=low'
        startMuted: true
        style:
          position: absolute
        url: ='/unifi/media/play/' + props.thingUid + ':low'
    - component: oh-button
      config:
        actionPropsParameterGroup: clickAction
        style:
          height: 100%
          margin: 0px
          opacity: 100%
          position: absolute
          top: 0px
          width: 100%
```

## Intercom Viewer

Scan the Protect NVR for an adopted UA-Intercom-Viewer or create a viewer Thing with its deviceId.
The NVR account needs viewer access.
Unsupported settings are undefined.
A complete read runs every 15 seconds and after each command.
Enable allowCommands only for trusted controls.
Commands use integer percentages or ON and OFF for switches.
The binding sends only the requested field and reports the value read back from Protect.

Set alarmProfileIds to the comma-separated IDs of all alarm profiles on the NVR to guard system-volume commands.
The guard accepts only armedVolume during armed, entry and breach states or disarmedVolume when every profile is disarmed.
It rejects commands during exit delay, conflicting profiles or incomplete reads.
An openHAB rule chooses when to send commands.
No viewer channel issues an alarm action or modifies the assigned cameras or profiles.

- `system-volume` (Dimmer, read/write) Keypad tones and system sounds.
- `call-volume` (Dimmer, read/write) Speaker level for intercom calls.
- `brightness` (Dimmer, read/write) Manual display brightness.
- `auto-brightness` (Switch, read/write) Use automatic display brightness.
- `weather` (Switch, read/write) Display weather information on the viewer.
- `camera-feeds` (Switch, read/write) Show camera feeds already assigned to the viewer.
- `continuous-monitoring` (Switch, read/write) Continuous monitor mode on the viewer.
- `connected` (Switch, read-only) Viewer connection reported by Protect.
- `arm-control` (Switch, read-only) Whether alarm controls are enabled on the viewer.
- `arm-profile-count` (Number, read-only) Number of alarm profiles assigned to the keypad.
- `camera-count` (Number, read-only) Number of cameras assigned to the viewer.
- `firmware` (String, read-only) Installed viewer firmware.
- `firmware-status` (String, read-only) Firmware update status reported by Protect.
- `updating` (Switch, read-only) Whether a firmware update is running.
- `arm-blocked` (Switch, read-only) Whether arm mode blocks device changes.
- `stream-limit` (Number, read-only) Concurrent streams supported by the viewer.
- `last-seen` (DateTime, read-only) Time the NVR last saw the viewer.
- `last-refresh` (DateTime, read-only) Time of the last verified viewer response.

## Protect sensor and security telemetry

Scan the NVR or add a child Thing with its Protect deviceId.
The NVR reads the selected device collections about every 15 seconds using the existing authenticated session.
Sensor changes also arrive as partial WebSocket updates.
One full request covers a device class regardless of the number of linked Items.
These channels use the Protect private API and depend on recorder permissions, device capabilities and firmware.

Use last-refresh to check when the controller answered and last-seen to check when the device reported to the controller.
Treat missing, stale or undefined measurements as unknown.
An absent tamper value differs from an explicit null, which reports no retained tamper.
On connection loss wait for current values before making decisions.
Use Item changes for automation and REFRESH for an explicit read.
Keep notification and volume preferences in openHAB rules.

### Profile scope

Set readCoverage=true on an armprofile Thing to request alarm membership.
This is independent of allowCommands.
The binding matches the profile's linked alarms to enabled include scopes and maps sensor addresses to their Protect device IDs.
The four membership channels contain sorted comma-separated IDs. An empty string means a verified empty group.
Validate coverage-valid, coverage-refresh and the exact members of each group before using a result.
Check each sensor's connectivity, tamper and contact states separately.
Scope describes the current profile configuration. It cannot prove which points were active when an earlier arm completed.
A paused rule contributes no devices. Incomplete links, unrecognized members, unsupported scopes and expired results invalidate coverage.
Entry and exit delays are seconds when supplied by the controller.

### Acknowledging retained tamper

Acknowledgement is disabled by default. Limit access to the command Item.
Only supported intrusion contact, motion and glass break devices are eligible.
An automation should identify the exact device and event, alert the operator, check for hazards and store the event identity before sending one command.
Link a String Item with autoupdate disabled to acknowledge-tamper.
The command must be the 13-digit epoch millisecond value of the observed tamper-time.
The binding reads the sensor again, requires a matching event, checks that the device is connected and requires every returned profile to be disarmed.
Entry contacts must be closed.
Never use this action for smoke or CO devices.
The tamper-result String pairs the event timestamp with CLEARED, REFUSED or UNCONFIRMED separated by a vertical bar.
Require a matching CLEARED and a fresh tamper-pending OFF before reporting success.
Do not retry an ambiguous result automatically. An acknowledgement does not verify a secure mount.

### Additional channels

The writable channels are acknowledge-tamper, alarm-signal and set-volume.
Use a DateTime Item for timestamps, a Switch for conditions and a String for membership lists.
Optional channels can remain undefined on unsupported hardware.

#### Sensors, sirens, stations and radio bridges

| Item type | Channel IDs |
| --- | --- |
| Switch | `connected`, `updating` |
| DateTime | `last-refresh`, `last-seen`, `connected-since`, `last-disconnect` |
| String | `firmware`, `firmware-status`, `model`, `device-name` |

#### Sensors and sirens

| Item type | Channel IDs |
| --- | --- |
| Switch | `battery-low`, `led-enabled` |
| Number | `radio-quality`, `radio-rssi`, `radio-snr` |
| String | `connection-type` |
| DateTime | `button-pressed-at` |

#### Sensor

| Item type | Channel IDs |
| --- | --- |
| Number | `reporting-interval`, `motion-sensitivity`, `motion-sensitivity-armed`, `glass-break-sensitivity`, `glass-break-sensitivity-armed` |
| Number | `aqi`, `co2`, `voc`, `tvoc`, `pm1` |
| Number | `pm25`, `pm10`, `nox` |
| Switch | `mounted-incorrectly`, `test-mode`, `tamper-pending`, `motion-active`, `motion-enabled` |
| Switch | `glass-break-enabled`, `alarm-enabled`, `leak-enabled`, `external-leak-enabled`, `smoke-ready` |
| Switch | `smoke-enabled`, `smoke-alarm`, `co-alarm`, `smoke-fault`, `co-fault` |
| Switch | `smoke-clean`, `smoke-end-of-life`, `smoke-testing`, `alarm-silenced`, `trouble-hushed` |
| Switch | `smoke-battery-low` |
| String | `mount`, `tamper-result`, `acknowledge-tamper`, `temperature-status`, `humidity-status` |
| String | `light-status` |
| DateTime | `tamper-time`, `open-changed-at`, `motion-at`, `glass-break-at`, `alarm-at` |
| DateTime | `extreme-value-at`, `leak-at`, `external-leak-at`, `smoke-alarm-at`, `co-alarm-at` |

#### Siren

Siren commands require `allowCommands=true` on the siren Thing.
Set `alarmProfileIds` and `smokeSensorIds` to the exact comma-separated IDs of all profiles and enabled smoke/CO sensors.
An empty list expects none.
The command path checks the connected siren, detector readiness and a fresh disarmed profile list.
An unexpected device, missing data, a detector alarm, fault or test, or an active profile blocks the write.
Enable commands only for trusted operators and rules.

Send ON to the command-only Switch `alarm-signal` for a five-second signal or OFF to request an explicit stop even when the last status was idle.
Send a whole percentage from 1 to 100 to the command-only Number `set-volume` to change the persistent level while idle.
A volume change affects subsequent alarms.
Use `autoupdate="false"` and never restore or replay commands.
These operations address one siren directly. They do not arm or disarm a profile or request dispatch.

The String `command-result` contains the operation, outcome and epoch milliseconds separated by vertical bars.
REPORTED means a fresh controller read matched, UNCHANGED means the level was already set, and REFUSED or BUSY means no write was sent.
Treat UNCONFIRMED as uncertain. Check the device before any further action.
Read the independent `sounding` and `volume` channels for telemetry. A controller report cannot verify physical sound or silence.

| Item type | Channel IDs |
| --- | --- |
| Switch | `sounding`, `sound-on-input`, `light-on-input` |
| DateTime | `activated-at` |
| Number | `volume`, `battery` |
| String | `input` |

#### Link station

| Item type | Channel IDs |
| --- | --- |
| Switch | `alarm-hub` |

#### Alarm profile

| Item type | Channel IDs |
| --- | --- |
| String | `title`, `state-since`, `entry-sensors`, `motion-sensors`, `glass-break-sensors` |
| String | `tamper-sensors` |
| Number | `entry-delay`, `exit-delay` |
| Switch | `arm-without-pin`, `coverage-valid` |
| DateTime | `last-refresh`, `coverage-refresh` |
