---
children:
  - ["doc/network", "UniFi Network"]
  - ["doc/protect", "UniFi Protect"]
  - ["doc/alarm", "UniFi Protect Alarm"]
  - ["doc/access", "UniFi Access"]
---

# UniFi Binding

The UniFi Binding integrates Ubiquiti UniFi devices into openHAB, covering the UniFi Network, UniFi Protect, and UniFi Access product families.

Installing this binding provides support for all three product families at once.
Each family has its own documentation, thing types, and channels, but they share a single `unifi:controller` bridge that holds the credentials for your UniFi console.
You configure the bridge once and attach Network, Protect, and Access things to it — one login per console, no matter how many devices you have.

## Supported Bridges

- **Controller**: This bridge represents a connection to a UniFi console.

One bridge per console is recommended. Network, Protect, and Access things all attach to the same bridge and share its session.

> **Multiple Consoles** If you have more then one UniFi console, like a dedicated UNVR, each console will require its own `unifi:controller` bridge along with a user that exists on that console as each handles its own login and session management.

## Bridge Configuration

Required configuration parameters are:

- **host**: Hostname or IP address of the UniFi console.
- **username**: Local user account on the UniFi console.
- **password**: Password for the local user account.

Additional optional parameters:

- **port**: Port on which the console is listening. Defaults to `443` (modern UniFiOS consoles). Legacy stand-alone Network controllers typically use `8443` — set this explicitly for those.
- **unifios**: Whether this is a UniFiOS console (UDM/UDR/UNVR/Cloud Key Gen2 Plus). Selects `/api/auth/login` (UniFiOS) vs `/api/login` (legacy). Defaults to `true`.
- **timeoutSeconds**: HTTP request timeout in seconds. Defaults to `30`.

## Usage

Configure a `unifi:controller` bridge, then attach things from any of the three product families to it.
Each family has its own documentation:

- [**UniFi Network**](doc/network.md) — wireless / wired clients, WLANs, PoE ports, access points, sites, vouchers.
- [**UniFi Protect**](doc/protect.md) — cameras, floodlights, environmental sensors, doorbells, doorlocks, chimes.
- [**UniFi Protect Alarm**](doc/alarm.md) — alarm profiles, sensors, sirens, Viewer, keypads, SuperLink HA and Speaking.
- [**UniFi Access**](doc/access.md) — doors, readers, door lock rules, emergency state, access events.

## Full Example

A typical UDM-Pro setup with all three families configured against the same local user looks like this in text config:

`.things` file:

```java
Bridge unifi:controller:udm "UDM Pro" [
    host="192.168.1.1",
    username="openhab",
    password="secret"
] {
    // Network child things attach directly to unifi:controller:
    // Thing unifi:wirelessClient:phone "My Phone" [ cid="aa:bb:cc:dd:ee:ff", site="default" ]

    // Protect NVR sub-bridge (inherits host/credentials from the parent):
    Bridge unifi:nvr nvr "Protect NVR" [] {
        // Thing unifi:camera front "Front Camera" [ deviceId="..." ]
    }

    // Access sub-bridge (inherits host/credentials from the parent):
    Bridge unifi:bridge access "UniFi Access" [ refreshInterval=300 ] {
        // Thing unifi:door main "Main Door" [ deviceId="..." ]
    }
}
```

> **Legacy thing IDs.** Newly discovered or created Protect and Access things use the `unifi:` binding ID. Things created with an earlier release keep their legacy `unifiprotect:` / `unifiaccess:` IDs and continue to work unchanged — there is no need to recreate them.

## Upgrading from earlier UniFi bindings

If you previously ran any of the UniFi Network, UniFi Protect, or UniFi Access bindings, follow these steps after upgrading.
New installations can skip to the next section.

### Step 1 — Create a `unifi:controller` bridge

All three family bindings now require a shared `unifi:controller` bridge that holds the console credentials.
**If you already have one (from the Network binding), skip ahead to Step 2.**

1. In the openHAB UI, add a new thing from the **UniFi Binding** → **UniFi Controller**.
1. Enter the **hostname**, **username**, and **password** of your UniFi console (the same credentials you previously had on your `unifiprotect:nvr` or `unifiaccess:bridge`).
1. For a modern UniFi OS console (UDM / UDM Pro / UDR / UNVR / Cloud Key Gen2 Plus) the defaults (`port=443`, `unifios=true`) are correct.

For a **legacy stand-alone Network Controller**, set `port=8443` and `unifios=false`.

> **Multiple Consoles** If you have more then one UniFi console, like a dedicated UNVR, each console will require its own `unifi:controller` bridge along with a user that exists on that console as each handles its own login and session management.

### Step 2 — Reparent existing things under the controller bridge

**Network binding users:** Your existing Network things (`unifi:wirelessClient`, `unifi:wlan`, `unifi:site`, etc.) already use `unifi:controller` as their bridge — no changes needed.
The controller bridge now serves as the shared authentication bridge for all three families, but its thing type UID and configuration parameters are unchanged.

**Protect and Access binding users:** `unifiprotect:nvr` and `unifiaccess:bridge` now inherit host/credentials from the parent `unifi:controller` bridge.
After upgrade they go `OFFLINE` until you set their parent:

1. In the openHAB UI, open your existing `unifiprotect:nvr` (or `unifiaccess:bridge`) thing, click **Edit**, and set its **Bridge** to the `unifi:controller` you created in Step 1. Save.
1. The thing comes back online. All child things (cameras, lights, sensors, doors, readers) stay linked — no action needed on those.
1. The old `hostname`/`username`/`password` fields stored on the Protect/Access bridge are silently ignored. You can remove them from your `.things` file or leave them.

**Text-config `.things` users:** nest Network, Protect, and Access things inside the controller bridge block:

```java
Bridge unifi:controller:home "UniFi Console" [ host="192.168.1.1", username="openhab", password="secret" ] {
    // Network things attach directly:
    Thing unifi:wirelessClient phone "My Phone" [ cid="aa:bb:cc:dd:ee:ff", site="default" ]

    // Protect NVR sub-bridge:
    Bridge unifiprotect:nvr nvr "Protect NVR" [] {
        Thing unifiprotect:camera front "Front Camera" [ deviceId="..." ]
    }

    // Access sub-bridge:
    Bridge unifiaccess:bridge access "Access" [ refreshInterval=300 ] {
        Thing unifiaccess:door main "Main Door" [ deviceId="..." ]
    }
}
```

### Step 3 — Install the UniFi binding (Karaf / manual installs only)

If you install addons via the openHAB UI addon manager, skip this step — it handles names automatically.

If you use `feature:install` or pin features in `runtime.cfg`, install `openhab-binding-unifi` — this single feature includes all three child bindings (Network, Protect, Access) automatically.

| Old feature name               | New feature name        |
| ------------------------------ | ----------------------- |
| `openhab-binding-unifi`        | `openhab-binding-unifi` |
| `openhab-binding-unifiprotect` | `openhab-binding-unifi` |
| `openhab-binding-unifiaccess`  | `openhab-binding-unifi` |

### What stays the same

- All thing type UIDs (`unifi:controller`, `unifi:wirelessClient`, `unifiprotect:nvr`, `unifiprotect:camera`, `unifiaccess:bridge`, `unifiaccess:door`, etc.) are unchanged.
- Channel UIDs, item links, rules, persistence, and UI widgets continue to work without edits.
- `.items` files do not need changes.

### Troubleshooting

- **`unifiprotect:nvr` or `unifiaccess:bridge` shows `CONFIGURATION_ERROR`:** the thing has no parent bridge. Complete Step 2 above.
- **`unifi:controller` bridge fails to authenticate:** if you have a legacy stand-alone Network Controller (not UniFi OS), add `port=8443` and `unifios=false` to the bridge configuration.
- **Things stuck in `UNINITIALIZED`:** the UniFi binding feature is not installed. Install `openhab-binding-unifi` which includes all child bindings.

## Session Sharing

The `unifi:controller` bridge authenticates once against the console when it comes online and shares that session with every child thing attached to it.
Protect and Access sub-bridges attached to the same controller bridge reuse the session directly — they never open their own login.
If the session expires the bridge re-authenticates automatically, and sessions are cached across openHAB restarts so a reboot typically does not require a fresh login.

### Alarm profile diagnostics

Enable readCoverage on at least one external arm profile to resolve inclusion rules. The read-only sensor-count channel counts unique sensors. Separate entry-count, motion-count, glass-break-count and tamper-count channels can overlap. Unknown mappings invalidate coverage. Link alarm-feed-connected or last-breach to start one shared update subscription. Last breach is observational and does not control the alarm. Link monitoring-status for the optional console integration status. It does not confirm dispatch or individual alarm routing.

## Conditional alarm panel assignments

The NVR bridge manages one Intercom Viewer and a list of approved alarm keypads. Control is off by default.
The read-only `surface-status` channel reports the current check, proposed action or reason for holding.
Start with the Viewer and leave the keypad list empty until you verify the Viewer.

| NVR setting | Meaning |
|-------------|---------|
| surfaceMode | OFF, PREVIEW for read-only inspection, or MANAGE for one verified change per pass |
| surfaceViewer | Adopted Viewer ID |
| surfaceNormal | Stay ID followed by Away ID, comma separated |
| surfaceSpecials | Approved special profile IDs, comma separated |
| surfaceKeypads | Explicit list of approved keypad IDs, comma separated |
| surfaceActiveOnly | Show just the active profile on the Viewer. Requires the two PIN settings below. |
| surfaceSharedPin | Allow a common PIN list for all managed profiles |
| surfacePinCredential | Protected system credential name beginning with protect-pins- |
| surfaceCertificate | SHA-256 fingerprint of the NVR TLS leaf certificate in hexadecimal, required for MANAGE |

When active-only mode is enabled, the Viewer normally shows Stay first and Away second.
An armed Stay, Away or special profile occupies the Viewer alone after the binding checks its assignment and PIN.
The controller can briefly show multiple profiles while adding and verifying a replacement.
After disarm the binding restores both normal profiles and their PINs before removing a displayed special profile.
If the feature is disabled, the standard layout remains in place and the special profile can use the third position.
Each approved keypad keeps Away. Its Night button switches from Stay to the active special profile and returns after disarm.
Newly discovered keypads are never automatically enrolled.

### Protected PIN settings

With active-only mode enabled, provide a systemd encrypted service credential to openHAB.
Use the credential name in the Thing configuration. Keep codes out of Thing configuration, Items and logs.
Use a name such as `protect-pins-home` and a service drop-in containing `LoadCredentialEncrypted=protect-pins-home:/etc/credstore.encrypted/protect-pins-home` in the Service section.
The plaintext schema is a JSON array of objects with exactly two string fields, `title` and `code`.
Use a distinct name for each four-digit code. Leading zeros are preserved.
Prepare the complete approved list using a private editor or secure pipe into systemd-creds.
The binding reads the credential from the service credential directory in memory. Changes to an encrypted service credential require a service restart.
All listed PINs authorize every managed profile. Avoid this mode for profile-specific guests.
An identical duplicate entry has no effect. Existing matching entries retain their titles.
An unexpected PIN, ambiguous name or unreadable value blocks changes. The binding never silently replaces or revokes a PIN.
To retire access, turn off management and remove the credential from both the configured list and Protect.
The binding limits input to 32 records and 8192 bytes. The NVR may impose a smaller limit.
When active-only mode is off, shared mode can also reuse the single identical PIN of both standard profiles without a service credential.

### Commissioning

Keep Protect app disarm available. Validate actual device firmware, Viewer position, PIN acceptance and return to the original order.
Verify each keypad separately before adding its ID. A readback cannot establish that a physical device accepts the PIN.
If data is incomplete or changing, the controller pauses and rechecks. It does not send arming, disarming, walkthrough or dispatch commands.
Review CREDENTIAL_UNAVAILABLE, PIN_CONFLICT, CHECK_REJECTED_CHANGE, ASSIGNMENT_MISMATCH or an unexpected layout directly in Protect.
An OFF setting stops management. It does not roll back a panel assignment or recover deleted codes.

### Power Distribution Pro

Configure a child of the Network controller with `Thing pduPro rack [ macAddress="aa:bb:cc:dd:ee:ff" ]`.
The monitoring channels use the existing device refresh. The USP-PDU-Pro reports AC load (`total`) and `budget` in watts, `status` and `seen`.
Use the controller index, e.g. `outlet05-power`. USB 01 through 04 expose name and relay. AC 05 through 20 also expose power (W), voltage (V), current (A) and factor.
Missing or invalid readings become UNDEF. Duplicate or mismatched outlet identities invalidate the table, as does a disconnected device or a last contact older than 120 seconds.

Use ON on a relay to restore power. For OFF, first send ON to the matching unlock channel, then OFF to that relay within 30 seconds.
Only one outlet may be unlocked at once. Any control attempt consumes the confirmation. Use autoupdate=false. The result channel records submission, while relay state comes only from observed device data.
Losing power to the host or network may require local recovery.
Send REQUEST, then CONFIRM to the same outlet cycle channel within 30 seconds, or CANCEL. Cycles use the native controller command and block repeats for 60 seconds.

## SuperLink Gateway HA diagnostics

The linkstation exposes read-only diagnostics in both Thing namespaces.
The cellular link, current uplink and last internet check are separate observations.
A standby link or a successful network check alone cannot confirm alarm delivery.
Protect may omit the cellular session start time. Missing or invalid samples stay undefined.

- `backup-battery-state` (String) — Battery condition reported by Protect, separate from charging and battery percentage.
- `cellular-internet` (Switch) — Last gateway internet check for the cellular path. This does not confirm alarm delivery.
- `failover-updated` (DateTime) — Time of the failover report from Protect.
- `cellular-rsrq` (Number) — Reference signal received quality in dB.

### Power, uplink and radio details

The station uses the existing Protect link station refresh. The radio uses the corresponding bridge refresh.
The client count includes paired devices even if they are offline. A missing, invalid or disconnected sample yields an undefined reading.
The radio reports `maxClients` as `client-limit`. This value may be lower than the number of paired devices. Do not use it to calculate remaining capacity.
No new network requests or device commands are needed.

| Thing | Channel | Type | Reading |
| --- | --- | --- | --- |
| linkstation | power-source | String | Active Power Source |
| linkstation | power-poe | Switch | PoE Power Input |
| linkstation | power-usb | Switch | USB Power Input |
| linkstation | power-external | Switch | External Power Input |
| linkstation | power-battery | Switch | Battery Present |
| linkstation | battery-mv | Number | Battery Voltage in mV |
| linkstation | battery-charging-state | String | Battery Charging State |
| linkstation | cellular-network | String | Cellular Network State |
| linkstation | cellular-technology | String | Cellular Technology |
| linkstation | cellular-roaming | Switch | Cellular Roaming |
| linkstation | cellular-updated | DateTime | Last Cellular Report |
| linkstation | cellular-snr | Number | Cellular Signal to Noise Ratio in dB |
| linkstation | cellular-slot | Number | Active SIM Slot |
| linkstation | active-uplink | String | Selected Uplink |
| linkstation | forced-uplink | String | Forced Uplink |
| linkstation | primary-status | String | Primary Path Status |
| linkstation | primary-link | Switch | Primary Link Check |
| linkstation | primary-address | Switch | Primary Address Check |
| linkstation | primary-route | Switch | Primary Route Check |
| linkstation | primary-internet | Switch | Primary Internet Check |
| linkstation | cellular-status | String | Cellular Path Status |
| linkstation | cellular-link | Switch | Cellular Link Check |
| linkstation | cellular-address | Switch | Cellular Address Check |
| linkstation | cellular-route | Switch | Cellular Route Check |
| radio | client-limit | Number | Radio Client Limit |
| radio | client-count | Number | Paired Radio Clients |

### Protect Speaking

Add a `unifi:protectSpeaking` Thing under the controller bridge. Set the profile ID, the shared Speaking rule ID, the controller certificate fingerprint and disjoint selected and retained camera lists.
Start with `allowCommands` off and verify the camera and recipient counts.
Enabling commands lets a rule pause selected Speaking notifications only when the designated profile is confirmed armed.
Set `manageDetection` to true as well to pause new Speaking detections on the selected cameras.
The binding journals the previously enabled detectors in openHAB storage and restores them when the profile clears.
Keep this storage and the Thing until `detection-held-count` reaches zero.
The shared rule keeps delivery for the retained cameras.
Use `in-sync` for notifications and `detection-paused`, `detection-enabled-count` and `detection-held-count` for classification.
The feature leaves microphone, recording, other audio detections and alarm settings unchanged.
