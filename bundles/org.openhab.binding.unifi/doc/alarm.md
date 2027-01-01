# UniFi Protect Alarm

Use the existing [Protect NVR](protect.md) to observe an Alarm Manager profile, check its sensor coverage and connect it to cameras or an Intercom Viewer.
Protect owns the alarm state, entry and exit delays, sirens and dispatch.
The same UniFi binding provides [Network and PDU controls](network.md#pdupro), [Access](access.md) and [Protect camera privacy](protect.md#camera-channels).
The binding uses the existing controller session and needs no separate polling service.
Start with read-only Items and enable each control separately if needed.

## Setup and discovery

1. Configure a [UniFi controller](../README.md) and its Protect NVR bridge. Keep credentials on the controller.
1. In Protect, adopt the devices and configure the external Alarm Manager profiles, sensors and cameras.
1. Scan the NVR from the Inbox. Add the Things you use. Check the profile title and device ID before linking any controls.
1. Set `readCoverage=true` on each profile whose sensor or camera membership you want to inspect.
1. Link `state` and `last-refresh` first. Compare a fresh read with Protect before adding rules.

| Thing         | Purpose                                                                | Data source                                         |
| ------------- | ---------------------------------------------------------------------- | --------------------------------------------------- |
| `armprofile`  | One external Alarm Manager profile                                     | Public profile API and optional console diagnostics |
| `sensor`      | Contact, motion, glass break, environmental, leak and smoke/CO sensors | Protect events and device reads                     |
| `siren`       | Status and optional direct commands                                    | Protect device API                                  |
| `viewer`      | Intercom Viewer display and sound                                      | Protect viewer API                                  |
| `linkstation` | Gateway, backup power and Alarm Hub terminals where available          | Protect link station API                            |
| `radio`       | Radio bridge connectivity                                              | Protect bridge API                                  |
| `fob`         | Key fob or keypad reported as a fob                                    | Public fob API and named button events              |
| `camera`      | Smart detections, snapshots and recordings                             | [Camera channels](protect.md)                       |

A controller may support only some of these APIs.
A local-only alarm mode does not provide external profiles.
Legacy Things retain the `unifiprotect` binding ID.
Use the complete channel UID shown in Main UI, including the bridge path.

## Profiles and transitions

Scan the NVR for an `armprofile` Thing per external profile.
This requires an NVR using the external alarm manager and API access to its profiles.
Each Thing is identified by the profile ID in `deviceId` and polls every three seconds.
Profile Things on the same NVR share scheduled reads for up to 1.5 seconds.
Explicit refreshes, pre-command checks and command readbacks always query Protect directly.
Local alarm manager modes use a different API.

| Channel        | Item type | Meaning                                                                                 |
| -------------- | --------- | --------------------------------------------------------------------------------------- |
| state          | String    | DISARMED, ARMING (exit delay), ARMED, BREACHING (entry delay) or BREACHED               |
| armed          | Switch    | OFF when disarmed, undefined during exit delay and ON while armed, entering or breached |
| linked-alarms  | Number    | Alarm links reported by this profile                                                    |
| has-pin        | Switch    | Whether a PIN is configured                                                             |
| transition-due | String    | Optional timestamp for a pending transition                                             |

Commands are disabled by default.
Set `allowCommands=true` only if all clients with item access are trusted to disarm the site.
The armed channel accepts ON and OFF, reads the profile back and never replays failed actions.
Profiles with a PIN or an unknown PIN setting are read-only.
Another active profile prevents switching profiles and an empty profile cannot be armed.
Protect determines how open triggers are treated.
The public API does not report a per-trigger bypass list.

| Channel                     | Item type | Meaning                                             |
| --------------------------- | --------- | --------------------------------------------------- |
| `title`, `state-since`      | String    | Profile label and reported transition time          |
| `entry-delay`, `exit-delay` | Number    | Profile delays in seconds                           |
| `arm-without-pin`           | Switch    | Setting reported by the controller                  |
| `last-refresh`              | DateTime  | Last successful state read                          |
| `alarm-feed-connected`      | Switch    | Event stream connection                             |
| `last-breach`               | DateTime  | Last breach observed for this profile since startup |

Linking either event channel starts a shared subscription.
A connection indicator says nothing about the current armed state.
Use `state` to distinguish a countdown from a confirmed arm.
In particular, a cancelled exit delay can go straight from `ARMING` to `DISARMED`.

## Reading coverage

Set readCoverage=true on an armprofile Thing to request alarm membership.
This is independent of allowCommands.
The binding matches the profile's linked alarms to enabled include scopes and maps sensor addresses to their Protect device IDs.
The four membership channels contain sorted comma-separated IDs. An empty string means a verified empty group.
Validate coverage-valid, coverage-refresh and the exact members of each group before using a result.
Check each sensor's connectivity, tamper and contact states separately.
Scope describes the current profile configuration. It cannot prove which points were active when an earlier arm completed.
A paused rule contributes no devices. Incomplete links, unrecognized members, unsupported scopes and expired results invalidate coverage.
Entry and exit delays are seconds when supplied by the controller.

| Channel                                                                    | Item type        | Interpretation                               |
| -------------------------------------------------------------------------- | ---------------- | -------------------------------------------- |
| `coverage-valid`, `coverage-refresh`                                       | Switch, DateTime | Completeness and freshness of the scope read |
| `sensor-count`                                                             | Number           | Distinct sensors across all four groups      |
| `entry-count`, `motion-count`, `glass-break-count`, `tamper-count`         | Number           | Membership of each group                     |
| `entry-sensors`, `motion-sensors`, `glass-break-sensors`, `tamper-sensors` | String           | Protect sensor IDs for each group            |

For example, a profile can monitor 20 contacts, four motion sensors and a glass break sensor.
That gives 25 distinct sensors when all 25 also report tamper.
Showing 20 contacts as the total would hide the motion and glass break coverage.
Keep profile exclusions, temporary bypasses and current open contacts separate in a user interface.

## Cameras and smart detections

A sensor can have a paired camera for visual context while the profile has zero camera triggers.
The binding resolves explicit camera references against the NVR inventory.
These channels do not change Alarm Manager rules or recording settings.

| Channel                | Item type | Meaning                                                  |
| ---------------------- | --------- | -------------------------------------------------------- |
| `paired-cameras`       | String    | Distinct cameras paired with covered sensors             |
| `paired-camera-count`  | Number    | Number of distinct cameras paired with covered sensors   |
| `trigger-cameras`      | String    | Cameras explicitly targeted by linked alarms             |
| `trigger-camera-count` | Number    | Number of cameras explicitly targeted by linked alarms   |
| `camera-zones`         | String    | Configured smart zone IDs on paired and targeted cameras |
| `camera-triggers`      | String    | Detection types in linked camera alarms                  |

The lists use Protect IDs.
`camera-zones` lists configured smart zones on the associated cameras, for example `front=1/2,side=3`.
Zone inventory alone cannot establish which zone fired or is armed.
An unsupported camera scope leaves the affected camera values undefined while sensor membership remains available.
For live detections use the camera's trigger channels, such as `smart-detect-zone-start`, and its snapshot channel.
Use those events as context only.

## Professional monitoring

Link a monitoring channel on an alarm profile to enable shared, read-only console checks.
Allow about one minute for a full cycle.
The integration and standalone detector routes are console-wide.
`monitoring-linked` refers to the selected profile only.

| Channel                | Item type | Meaning                                                                                            |
| ---------------------- | --------- | -------------------------------------------------------------------------------------------------- |
| `monitoring-status`    | String    | Integration status reported by UniFi OS                                                            |
| `monitoring-mode`      | String    | Noonlight integration mode reported by UniFi OS                                                    |
| `monitoring-linked`    | Switch    | Whether this profile references the Noonlight integration                                          |
| `monitoring-refresh`   | DateTime  | Last successful integration status read                                                            |
| `dispatch-pending`     | Number    | Number of pending dispatches reported by Protect across the recorder                               |
| `smoke-dispatch-count` | Number    | Distinct sensor references in enabled explicit Noonlight smoke routes across the console           |
| `smoke-dispatch-delay` | Number    | Configured confirmation window in seconds when unambiguous                                         |
| `smoke-no-response`    | String    | Configured action on confirmation timeout when unambiguous                                         |
| `co-dispatch-count`    | Number    | Distinct sensor references in enabled explicit Noonlight carbon monoxide routes across the console |
| `co-dispatch-delay`    | Number    | Configured confirmation window in seconds when unambiguous                                         |
| `co-no-response`       | String    | Configured action on confirmation timeout when unambiguous                                         |

For Noonlight, check account status, mode and the selected profile link together.
A test-mode integration can still show an active subscription.
Smoke and CO counts cover enabled explicit inclusion rules that target the integration.
Separate rule windows are independent of the profile's entry delay.
If windows disagree or a route cannot be decoded, the affected details remain undefined.
Pending counts represent a point-in-time read and may miss short events.
None of these channels certifies end-to-end availability, receipt or dispatch.
Use the provider's own confirmation process for those checks.
No channel sends or cancels a dispatch.

## Gateways and Alarm Hub

| Channel              | Item type | Meaning                                                         |
| -------------------- | --------- | --------------------------------------------------------------- |
| `alarm-hub`          | Switch    | Whether the station identifies as an Alarm Hub                  |
| `up-since`           | DateTime  | Time the gateway started                                        |
| `gateway-uptime`     | Number    | Time since startup in seconds                                   |
| `backup-battery`     | Number    | Reported backup battery percentage                              |
| `backup-charging`    | Switch    | Whether the backup battery is charging                          |
| `external-power`     | Switch    | Whether the gateway reports external power                      |
| `cellular-connected` | Switch    | Connection reported by the modem                                |
| `cellular-since`     | DateTime  | Start of the current cellular connection                        |
| `cellular-signal`    | Number    | Raw signal strength reported by the modem                       |
| `cellular-quality`   | Number    | Signal quality percentage reported by the modem                 |
| `cellular-carrier`   | String    | Mobile operator reported by the modem                           |
| `failover-active`    | Switch    | Whether the gateway reports an active failover                  |
| `hub-armed`          | String    | Alarm Hub arm state                                             |
| `hub-battery`        | String    | Backup battery status                                           |
| `hub-voltage`        | Number    | Battery voltage reported by the hub                             |
| `hub-charging`       | String    | Hub battery charging state                                      |
| `hub-cover`          | String    | Enclosure cover status                                          |
| `hub-tamper`         | String    | Hub tamper state                                                |
| `hub-inputs`         | String    | Input number and terminal state including idle contact position |
| `hub-outputs`        | String    | Output number and terminal state                                |

Use `gateway-uptime` for the gateway and `cellular-since` for the modem session.
Persist the latter and `cellular-connected` with an openHAB persistence service to inspect interruptions.
A normal SuperLink station can report uptime while returning no power, cellular or failover object.
SuperLink Gateway HA supplies separate power, modem and WAN observations.
Only an Alarm Hub can report terminal state.
A gateway can keep reporting its primary connection while the Bluetooth radio reconnects.
The binding leaves absent fields undefined and does not infer backup coverage from the radio link.
Hub terminal lists use entries such as `1=cut,2=idle/closed`.
These are read-only.
No relay is operated.

### SuperLink Gateway HA

Use the `linkstation` Thing to monitor power and both WAN paths.
Use `radio` for the paired client count and check each sensor or siren directly for live connectivity.
Both Things also provide the [common status channels](#sensors-sirens-stations-and-radio-bridges).

| Thing       | Channel                  | Type     | Meaning                                                       |
| ----------- | ------------------------ | -------- | ------------------------------------------------------------- |
| linkstation | `backup-status`          | String   | [Backup path status](#cellular-backup-and-independent-checks) |
| linkstation | `backup-battery-state`   | String   | Battery condition                                             |
| linkstation | `cellular-internet`      | Switch   | Last backup internet check                                    |
| linkstation | `failover-updated`       | DateTime | Time of the gateway's failover report                         |
| linkstation | `cellular-rsrq`          | Number   | Reference signal received quality in dB                       |
| linkstation | `power-source`           | String   | Active Power Source                                           |
| linkstation | `power-poe`              | Switch   | PoE Power Input                                               |
| linkstation | `power-usb`              | Switch   | USB Power Input                                               |
| linkstation | `power-external`         | Switch   | External Power Input                                          |
| linkstation | `power-battery`          | Switch   | Battery Present                                               |
| linkstation | `battery-mv`             | Number   | Battery Voltage in mV                                         |
| linkstation | `battery-charging-state` | String   | Battery Charging State                                        |
| linkstation | `cellular-network`       | String   | Cellular Network State                                        |
| linkstation | `cellular-technology`    | String   | Cellular Technology                                           |
| linkstation | `cellular-roaming`       | Switch   | Cellular Roaming                                              |
| linkstation | `cellular-updated`       | DateTime | Last Cellular Report                                          |
| linkstation | `cellular-snr`           | Number   | Cellular Signal to Noise Ratio in dB                          |
| linkstation | `cellular-slot`          | Number   | Active SIM Slot                                               |
| linkstation | `active-uplink`          | String   | Selected Uplink                                               |
| linkstation | `forced-uplink`          | String   | Forced Uplink                                                 |
| linkstation | `primary-status`         | String   | Primary Path Status                                           |
| linkstation | `primary-link`           | Switch   | Primary Link Check                                            |
| linkstation | `primary-address`        | Switch   | Primary Address Check                                         |
| linkstation | `primary-route`          | Switch   | Primary Route Check                                           |
| linkstation | `primary-internet`       | Switch   | Primary Internet Check                                        |
| linkstation | `cellular-status`        | String   | Cellular Path Status                                          |
| linkstation | `cellular-link`          | Switch   | Cellular Link Check                                           |
| linkstation | `cellular-address`       | Switch   | Cellular Address Check                                        |
| linkstation | `cellular-route`         | Switch   | Cellular Route Check                                          |
| radio       | `client-limit`           | Number   | Radio Client Limit                                            |
| radio       | `client-count`           | Number   | Paired Radio Clients                                          |

The gateway can report a `client-limit` below the number of paired clients.
Use this raw controller value for diagnostics only.
Avoid calculating remaining capacity from it.
An absent session timestamp, signal metric or forced uplink remains undefined.
Check `power-source` for the active source. The individual inputs describe available sources.

## Keypads and key fobs

Only devices listed by the public fob endpoint are discovered here.
The Intercom Viewer is a separate Thing.
The fob also supports `connected`, `last-refresh`, `device-name`, `model`, `battery-low`, `radio-quality` and `radio-rssi`.

| Channel                      | Item type | Meaning                                        |
| ---------------------------- | --------- | ---------------------------------------------- |
| `has-keypad`                 | Switch    | Has Keypad reported by Protect                 |
| `fob-away`                   | String    | Away State reported by Protect                 |
| `fob-battery`                | Number    | Battery Percentage reported by Protect         |
| `arm-control`                | Switch    | Arm Control Enabled reported by Protect        |
| `arm-profile`                | String    | Arm Profile ID reported by Protect             |
| `night-profile`              | String    | Night Profile ID reported by Protect           |
| `keypad-beep`                | Switch    | Keypad Beep Enabled reported by Protect        |
| `keypad-volume`              | Number    | Keypad Beep Volume reported by Protect         |
| `arm-indicator-enabled`      | Switch    | Arm Indicator Enabled reported by Protect      |
| `arm-indicator-interval`     | Number    | Arm Indicator Interval reported by Protect     |
| `arm-indicator-brightness`   | Number    | Arm Indicator Brightness reported by Protect   |
| `night-indicator-enabled`    | Switch    | Night Indicator Enabled reported by Protect    |
| `night-indicator-interval`   | Number    | Night Indicator Interval reported by Protect   |
| `night-indicator-brightness` | Number    | Night Indicator Brightness reported by Protect |
| `button`                     | Trigger   | Named button press reported by Protect         |

The `button` channel fires on named button events, for example `night` or `function`.
A button press expresses intent.
Read the profile state for the result.
The binding does not expose PIN digits or send keypad actions.

## Intercom Viewer

See [conditional alarm panel assignments](../README.md#conditional-alarm-panel-assignments) for the optional NVR settings that manage the Viewer and approved keypads.
Use preview mode to inspect assignments before enabling changes.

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

### Smoke and CO events

The `alarm` trigger reports `smoke` or `CO` in both namespaces.
If Protect sends missing or unrecognized alarm metadata, the event still opens `alarm-contact` with an empty trigger payload.
Keep the alert active and leave the hazard type unknown.
Use `smoke-alarm`, `co-alarm` and their timestamps to check current detector reports separately.

### Acknowledging retained tamper

Acknowledgement requires `allowTamperAcknowledgement=true` on the sensor and is disabled by default. Limit access to the command Item.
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

The device commands in this section are `acknowledge-tamper`, `alarm-signal` and `set-volume`.
Use a DateTime Item for timestamps, a Switch for conditions and a String for membership lists.
Optional channels can remain undefined on unsupported hardware.

#### Sensors, sirens, stations and radio bridges

| Item type | Channel IDs                                                       |
| --------- | ----------------------------------------------------------------- |
| Switch    | `connected`, `updating`                                           |
| DateTime  | `last-refresh`, `last-seen`, `connected-since`, `last-disconnect` |
| String    | `firmware`, `firmware-status`, `model`, `device-name`             |

#### Sensors and sirens

| Item type | Channel IDs                                |
| --------- | ------------------------------------------ |
| Switch    | `battery-low`, `led-enabled`               |
| Number    | `radio-quality`, `radio-rssi`, `radio-snr` |
| String    | `connection-type`                          |
| DateTime  | `button-pressed-at`                        |

#### Sensor

| Item type | Channel IDs                                                                                                                        |
| --------- | ---------------------------------------------------------------------------------------------------------------------------------- |
| Number    | `reporting-interval`, `motion-sensitivity`, `motion-sensitivity-armed`, `glass-break-sensitivity`, `glass-break-sensitivity-armed` |
| Number    | `aqi`, `co2`, `voc`, `tvoc`, `pm1`                                                                                                 |
| Number    | `pm25`, `pm10`, `nox`                                                                                                              |
| Switch    | `mounted-incorrectly`, `test-mode`, `tamper-pending`, `motion-active`, `motion-enabled`                                            |
| Switch    | `glass-break-enabled`, `alarm-enabled`, `leak-enabled`, `external-leak-enabled`, `smoke-ready`                                     |
| Switch    | `smoke-enabled`, `smoke-alarm`, `co-alarm`, `smoke-fault`, `co-fault`                                                              |
| Switch    | `smoke-clean`, `smoke-end-of-life`, `smoke-testing`, `alarm-silenced`, `trouble-hushed`                                            |
| Switch    | `smoke-battery-low`                                                                                                                |
| String    | `mount`, `tamper-result`, `acknowledge-tamper`, `temperature-status`, `humidity-status`                                            |
| String    | `light-status`                                                                                                                     |
| DateTime  | `tamper-time`, `open-changed-at`, `motion-at`, `glass-break-at`, `alarm-at`                                                        |
| DateTime  | `extreme-value-at`, `leak-at`, `external-leak-at`, `smoke-alarm-at`, `co-alarm-at`                                                 |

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

| Item type | Channel IDs                                    |
| --------- | ---------------------------------------------- |
| Switch    | `sounding`, `sound-on-input`, `light-on-input` |
| DateTime  | `activated-at`                                 |
| Number    | `volume`, `battery`                            |
| String    | `input`                                        |

### Pairing and environmental settings

| Channel                  | Item type | Meaning                                      |
| ------------------------ | --------- | -------------------------------------------- |
| `paired-camera`          | String    | Protect camera ID associated with the sensor |
| `radio-bridge`           | String    | Protect bridge ID reported by the sensor     |
| `temperature-monitoring` | Switch    | Whether Protect monitors this reading        |
| `temperature-low-limit`  | Number    | Low threshold in °C                          |
| `temperature-high-limit` | Number    | High threshold in °C                         |
| `humidity-monitoring`    | Switch    | Whether Protect monitors this reading        |
| `humidity-low-limit`     | Number    | Low threshold in %                           |
| `humidity-high-limit`    | Number    | High threshold in %                          |
| `light-monitoring`       | Switch    | Whether Protect monitors this reading        |
| `light-low-limit`        | Number    | Low threshold in lx                          |
| `light-high-limit`       | Number    | High threshold in lx                         |

## Examples

### Things

Add the following children inside the existing NVR bridge in a Things file.
Use the actual device IDs and only create devices that exist.
The example keeps profile control disabled.

```java
Thing armprofile away "Away" [ deviceId="profileAway", readCoverage=true ]
Thing sensor entry "Entry Contact" [ deviceId="entryId" ]
Thing camera front "Front Camera" [ deviceId="cameraId" ]
Thing viewer hall "Hall Viewer" [ deviceId="viewerId", allowCommands=false, alarmProfileIds="profileAway", armedVolume=100, disarmedVolume=1 ]
```

### Items

Replace the example channel UIDs with the UIDs from the Things page.
The example assumes an NVR bridge with the UID `unifi:nvr:console:recorder` under `unifi:controller:console`.

```java
String   AwayState        "Away [%s]"             { channel="unifi:armprofile:console:recorder:away:state" }
DateTime AwayRead         "Last profile read"     { channel="unifi:armprofile:console:recorder:away:last-refresh" }
Switch   AwayScopeValid   "Coverage valid"        { channel="unifi:armprofile:console:recorder:away:coverage-valid" }
Number   AwaySensors      "Distinct sensors [%d]" { channel="unifi:armprofile:console:recorder:away:sensor-count" }
String   AwayMonitoring   "Monitoring [%s]"       { channel="unifi:armprofile:console:recorder:away:monitoring-status" }
Switch   AwayLinked       "Monitoring linked"     { channel="unifi:armprofile:console:recorder:away:monitoring-linked" }
String   EntryCamera      "Paired camera [%s]"    { channel="unifi:sensor:console:recorder:entry:paired-camera" }
Dimmer   HallSystemVolume "System volume [%d %%]" { channel="unifi:viewer:console:recorder:hall:system-volume", autoupdate="false" }
```

### Rules

This Rules DSL example logs a camera event when the profile is armed and the last state read is recent.

```java
rule "Log a smart detection while armed"
when
    Channel "unifi:camera:console:recorder:front:smart-detect-zone-start" triggered
then
    if (AwayState.state.toString == "ARMED" && AwayRead.state instanceof DateTimeType &&
        (AwayRead.state as DateTimeType).getInstant.isAfter(now.minusSeconds(15).toInstant)) {
        logInfo("protect.camera", "Front camera detected {}", receivedEvent)
    }
end
```

The following optional rule illustrates a single-profile recorder.
Enable Viewer commands only after setting the guard to the complete set of profile IDs.
With multiple profiles evaluate all their current states together.
Require every profile to be disarmed before lowering the volume.
Leave the value alone during countdowns, conflicting states and missing reads.
The binding rechecks guarded writes at the recorder.
This rule leaves call volume alone.

```java
rule "Set hall system volume after a confirmed transition"
when
    Item AwayState changed or
    Item HallSystemVolume changed from UNDEF
then
    val mode = AwayState.state.toString
    if ((mode == "ARMED" || mode == "DISARMED") && HallSystemVolume.state instanceof PercentType) {
        val target = if (mode == "ARMED") 100 else 1
        if ((HallSystemVolume.state as PercentType).intValue != target) {
            HallSystemVolume.sendCommand(target)
        }
    }
end
```

## Verification and troubleshooting

1. Compare the profile title, state and both delays with Protect. Observe `last-refresh` advancing.
1. Compare each membership list with Alarm Manager. Check sensor connectivity separately.
1. Observe a normal exit countdown and a normal disarm. Check timestamps for the first confirmed arm and the system volume readback.
1. Check that cancelled arming leaves the Viewer quiet and that call volume stays unchanged.
1. During planned maintenance, wait for fresh reads after reconnect. Treat old or undefined data as unknown. Preserve genuine breach, tamper, smoke and CO alerts.
1. If an optional channel stays undefined, verify device capability, permissions and firmware before changing any rule. Never replay alarm commands to repair a stale display.

## Cellular backup and independent checks

Link a String Item to the read-only `backup-status` channel on a SuperLink gateway.
The channel uses a complete Protect reading.
HA models report a selected WAN and separate modem, link, address, route and internet checks.
Other models use the cellular connection and failover flags.

| Value                        | Meaning                                                                                                                             |
| ---------------------------- | ----------------------------------------------------------------------------------------------------------------------------------- |
| `CELLULAR_STANDBY`           | The HA gateway uses the primary WAN and the modem has link, address and route.                                                      |
| `CELLULAR_ACTIVE`            | The HA gateway selected the backup path and its internet check passed. On older models both connection and failover flags are true. |
| `CELLULAR_ACTIVE_UNVERIFIED` | The HA gateway selected the connected backup path without a passing internet check.                                                 |
| `CELLULAR_CONNECTED`         | Older models report cellular connected with failover inactive.                                                                      |
| `CELLULAR_DISCONNECTED`      | Cellular is disconnected with failover inactive. This can occur in standby.                                                         |
| `FAILOVER_WITHOUT_CELLULAR`  | Failover is active and cellular reports disconnected.                                                                               |
| `UNDEF`                      | The gateway is offline, a required flag is unavailable, or a partial update awaits a full reading.                                  |

During standby, `cellular-internet` can be OFF while the modem link is up.
Check `active-uplink`, `primary-internet`, `cellular-internet` and `failover-updated` together.
Use `last-refresh` to limit the age of a reading. Treat lost controller access as unknown.
A gateway reading or an active monitoring subscription cannot confirm that a monitoring provider received an event.

### UniFi Site Manager API

The binding reads Protect locally and requires no Site Manager credential.
An independent observer can query the Protect bridge through the UniFi Cloud Connector.
Keep its result and observation time in separate Items so a cloud outage cannot affect local alarm operation.
Site Manager device inventory has a separate update timestamp. It cannot establish live cellular connectivity.
A Connector request depends on access to the console. Confirm independent outage reporting on the actual hardware before relying on it.

## Speaking notifications

Add a `protectSpeaking` Thing under the UniFi controller that hosts Protect.
This optional Thing needs the console Alarm Manager API and a controller account that can read profiles and notification rules.
Use one owner per shared Speaking rule.
Start with commands disabled.

```java
Thing unifi:protectSpeaking:console:rooms "Room speech" (unifi:controller:console) [
    profileId="00000000-0000-4000-8000-000000000001",
    certificate="<controller-leaf-certificate-sha256>",
    sharedRuleId="00000000-0000-4000-8000-000000000002",
    selectedCameras="000000000001,000000000002",
    retainedCameras="000000000003",
    allowCommands=false
]
```

Replace the certificate placeholder with the verified SHA-256 fingerprint of the controller leaf certificate using 64 lowercase hexadecimal digits without separators.
Use the external profile UUID, the shared notification UUID and two disjoint lists of camera MAC addresses.
Each camera must have one individual Speaking rule.
The shared rule must include all cameras or exactly the retained cameras.
Use simple, noncritical Notify actions with explicit receivers.
Compound rules, alarm profile membership, unexpected scopes and extra actions prevent changes.

Link a Switch to `paused` with autoupdate disabled.
After checking membership and normal delivery, set `allowCommands=true` to permit a rule to send ON while the configured profile is armed.
ON pauses the selected individual notifications and limits the shared notification to retained cameras.
OFF restores the individual notifications and the all-camera scope after that profile disarms.
A command that disagrees with the current profile cannot change notification settings.
By default detection settings are unchanged.
It never changes arming or disarming.
Before removing the Thing, restore delivery and verify the original settings in Protect.

The channels `paused-count`, `camera-count` and `recipient-count` show the paused and selected camera counts and distinct recipient identifiers.
Use `shared-restricted`, `profile-active`, `in-sync` and `last-refresh` to verify the result.
A partial change leaves `paused` undefined and `in-sync` off.
The binding reads back after changes and polls once a minute.
A rule can request a refresh and retry outstanding differences after a connection failure.
Use confirmed profile events and check freshness before sending commands.

### Speaking event detection

Set `manageDetection=true` to expose Speaking detection state on the selected cameras.
With `allowCommands=true` the binding also follows the profile during periodic checks and when a matching pause command arrives.
A refresh only reads state.
To request immediate reconciliation without changing delivery, send ON to `detection-paused` when the profile is armed or OFF after it disarms.
A mismatched command cannot override Protect.
Only previously enabled Speaking detectors are restored.
The binding keeps a restoration journal in openHAB storage across restarts.
Leave the Thing, its camera membership and storage intact until the held count returns to zero.
Use only one owner per camera.

The Number channels `detection-enabled-count` and `detection-held-count` report current Speaking detectors and pending restorations.
The Switch `detection-paused` is undefined when the result cannot be confirmed.
Check the camera settings and journal before resolving an unconfirmed write.
The binding does not resend an unresolved change in the same direction.
Other audio detections, microphones, recordings, existing events and cameras outside the selected group are left alone.
