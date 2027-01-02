# 29 — Device management (MDM) and remote screen sessions

Status: contract agreed 2026-11-11. Backend task: `device-management` in the DynamicONE repo.

## 1. Purpose

Company phones and tablets are managed from DynamicONE instead of Intune. The app is the
**device owner** of the phone. The office can see each device's state, send commands
(lock, ring, message, reboot, factory reset) and apply a small set of restrictions. With the
driver's approval the office can watch the screen and, when the accessibility service is on,
operate it remotely.

Decisions taken by the owner:

- The app is the device owner. Intune is removed from these devices.
- A remote session starts only after the driver accepts it on the phone. A permanent
  notification is visible for the whole session and the driver can stop it at any time.
- A device is managed even when nobody is signed in, so the device has its own credential.
  It never uses the driver's access token for MDM calls.

## 2. Device credential

All MDM calls go to `{API_BASE_URL}mdm/…` (`/api/driver/v1/mdm/…`) over HTTPS.

Enrolment returns `deviceId` and `deviceSecret`. Every later call sends

```
Authorization: Device {deviceId as 32 hex digits}.{deviceSecret}
```

The secret is stored with `KeystoreCryptoBox` like the session tokens. It survives sign-out.
A `401` with code `device_not_enrolled` means the device was retired on the server: delete
the credential, stop the check-in worker and clear the applied restrictions.

Errors are `application/problem+json` with a `code` extension, like the rest of the Driver API.

## 3. Endpoints

### 3.1 `POST mdm/enroll` (no credential)

```json
{
  "enrollmentCode": "K7Q2-M9XD",
  "installationId": "uuid (SessionPreferences.installationId())",
  "manufacturer": "HAMMER",
  "model": "Iron 5",
  "serialNumber": "optional, device owner only",
  "osVersion": "14",
  "sdkInt": 34,
  "appVersion": "0.3.0",
  "appVersionCode": 4,
  "isDeviceOwner": true,
  "deviceKind": "phone"
}
```

`200`:

```json
{ "deviceId": "uuid", "deviceSecret": "43 url-safe characters", "checkInSeconds": 900 }
```

`404 enrollment_code_invalid` for an unknown, used or expired code. `400 validation_failed`
for a malformed body. The code is 8 characters from `23456789ABCDEFGHJKLMNPQRSTUVWXYZ`; the
dash and letter case are ignored by the server.

Enrolling an `installationId` that is already enrolled replaces its secret (re-enrolment
after a reinstall).

`deviceKind` is `phone` or `tablet` (smallest screen side 600 dp or more), sent since app 0.15.1 at
enrolment and at every check-in. A build that leaves it out is taken for a phone by the server, and a
phone starts app control from the shared phone list at enrolment (§13): a truck tablet enrolled that way
lost TomTom and the Webfleet apps (26 December 2026). A tablet keeps all its apps; the office can still
switch app control on for it by hand.

### 3.2 `POST mdm/check-in`

Sent on enrolment, every `checkInSeconds` (WorkManager periodic, minimum 15 minutes), on app
start, on a `device.command` push, and after finishing a command.

```json
{
  "appVersion": "0.3.0",
  "appVersionCode": 4,
  "osVersion": "14",
  "sdkInt": 34,
  "securityPatch": "2026-08-05",
  "isDeviceOwner": true,
  "accessibilityEnabled": false,
  "batteryPercent": 81,
  "isCharging": false,
  "networkType": "wifi | cellular | none",
  "storageFreeMb": 41200,
  "storageTotalMb": 118000,
  "pushToken": "FCM token or null",
  "locale": "tr-TR",
  "policyVersionApplied": 3
}
```

`pushToken` (app 0.6.1): when Firebase cannot give the token in time, the app sends the token of its last
check-in instead of `null`; `null` only from a phone that never had one. The server drops its stored token on
`null` and then sends no `device.command` push (docs/12 row 24).

`200`:

```json
{
  "checkInSeconds": 900,
  "policy": {
    "version": 3,
    "blockFactoryReset": true,
    "blockUnknownSources": true,
    "blockUsbFileTransfer": false,
    "blockSafeBoot": true,
    "blockAddUser": true
  },
  "commands": [
    { "id": "uuid", "type": "ring", "payload": { }, "expiresAt": "2026-11-11T12:00:00Z" }
  ]
}
```

A command is returned until its result is posted or it expires. Execute each `id` once
(keep the handled ids locally).

### 3.3 `POST mdm/commands/{id}/result`

```json
{ "status": "succeeded | failed | unsupported", "detail": "optional, max 500 characters" }
```

`204`. `404 command_not_found` when the command is not this device's. Posting twice is harmless.

### 3.4 Command types

| type | payload | device action | needs device owner |
|---|---|---|---|
| `sync` | — | nothing; the check-in itself is the answer | no |
| `ring` | `{ "seconds": 60 }` | play the alarm sound at full volume until dismissed or the time is up | no |
| `message` | `{ "title": "…", "body": "…" }` | high-priority notification with the text | no |
| `lock` | — | `DevicePolicyManager.lockNow()` | admin or owner |
| `reboot` | — | `DevicePolicyManager.reboot()` | yes |
| `wipe` | — | `DevicePolicyManager.wipeData(0)`; post `succeeded` first | yes |
| `remoteSession.request` | `{ "sessionId": "uuid", "requestedBy": "Erkan Barlaz", "expiresAt": "…" }` | full-screen consent prompt, see §4 | no |
| `remoteSession.end` | `{ "sessionId": "uuid" }` | stop the stream if it is this session | no |

Answer `unsupported` for an unknown type or when the device-owner requirement is not met.

Later sections add commands: `app.update` (§5.1), `locate` (§6.4), `app.uninstall` (§11.1), `app.install` (§13.1)
`apps.removeUnlisted` (§13.2), `print.document` and `print.test` (§23). §15 adds the SIM card report to the check-in.

### 3.5 Policy

Applied only when the app is device owner, through `addUserRestriction` /
`clearUserRestriction`:

| field | restriction |
|---|---|
| `blockFactoryReset` | `DISALLOW_FACTORY_RESET` |
| `blockUnknownSources` | `DISALLOW_INSTALL_UNKNOWN_SOURCES` |
| `blockUsbFileTransfer` | `DISALLOW_USB_FILE_TRANSFER` |
| `blockSafeBoot` | `DISALLOW_SAFE_BOOT` |
| `blockAddUser` | `DISALLOW_ADD_USER` |

The app also calls `setUninstallBlocked(admin, packageName, true)` on itself while enrolled.
Store the applied `version` and report it as `policyVersionApplied`.

### 3.6 Push

Data-only, high priority: `{ "type": "device.command" }`. The app answers with a check-in
(an `app.update` is handed to the worker's check-in, §5.1).
Nothing else is in the push.

## 4. Remote session

1. The office asks for a session. The device receives `remoteSession.request`.
2. The app shows a full-screen prompt (same mechanism as the wake-up call): who is asking,
   **Accept** / **Decline**. It expires at `expiresAt` (90 seconds).
3. Decline or timeout → `POST mdm/remote-sessions/{sessionId}/decline` (`204`), then post the
   command result `succeeded`.
4. Accept → the system MediaProjection dialog → a foreground service of type
   `mediaProjection` with a permanent notification "Ofis ekranınızı görüyor" and a **Stop**
   action → the WebSocket below.

### 4.1 `GET mdm/remote-sessions/{sessionId}/stream` (WebSocket, device credential header)

Device → server:

- text `{"t":"hello","w":720,"h":1600,"control":true}` first. `w`/`h` are the pixel size of
  the frames. `control` is true when the accessibility service is enabled.
  Since 0.23.0 also `"voice":true`: the app plays the office's voice (§21.2).
- binary: one complete JPEG per message. Start at about 5 frames per second, longest side
  960 px, quality 50. Skip a frame when the previous send has not finished.
- text `{"t":"rotate","w":1600,"h":720}` when the size changes.
- text `{"t":"bye","reason":"driver_stopped | projection_lost | error"}` before closing.

Server → device (text), coordinates are fractions 0..1 of the frame:

- `{"t":"tap","x":0.5,"y":0.31}`
- `{"t":"long","x":0.5,"y":0.31}`
- `{"t":"swipe","x1":0.5,"y1":0.8,"x2":0.5,"y2":0.2,"ms":300}`
- `{"t":"key","k":"back | home | recents | notifications"}`
- `{"t":"key","k":"backspace | enter"}` — the office's keyboard (since 0.4.0): backspace removes the
  selection or the character before the cursor of the focused field; enter is the keyboard's action
  key (`ACTION_IME_ENTER`, API 30+) or a new line in a multi-line field
- `{"t":"text","v":"typed text"}` — set on the focused editable node (replaces its content)
- `{"t":"type","v":"a"}` — since 0.4.0: inserted at the cursor of the focused editable node. A
  password field shows only dots, so the service remembers what it typed there itself; content
  somebody typed on the phone is replaced
- `{"t":"quality","fps":5,"maxSide":960,"q":50}`
- `{"t":"end"}` — the office closed the session

Input messages are ignored when the accessibility service is off. The socket closes with
`4401` for a bad credential and `4404` when the session is not this device's or is over.

### 4.2 Accessibility service

Gestures use `AccessibilityService.dispatchGesture`, keys use `performGlobalAction`. The
service is off by default. It is turned on once per device: by hand in Settings, or by the
app itself when it holds `WRITE_SECURE_SETTINGS` (granted over adb on the test device:
`adb shell pm grant com.dynamictransport.dynamicone android.permission.WRITE_SECURE_SETTINGS`).
Outside an accepted session the service does one thing on its own: it switches the SIM's data
roaming on in the phone's settings (§20, since 0.22.2), and its mobile data (since 0.22.4).

Since 0.4.0 the service declares `android:isAccessibilityTool="true"`. Android 14+ drops touches
injected by a service that is not an accessibility tool on views an app marks as sensitive
(`accessibilityDataSensitive`): Google Play's Install / Continue buttons did not react to the
office's taps (seen on the test phone, 3 December 2026). The app is not distributed through Play,
so the declaration needs no store approval.

### 4.3 Remote help stays on (0.21.0, owner's decision 2026-12-28)

The owner's decision: remote help is on by default on a managed device and the driver must not be able to take
it away. The screen is still shown and operated only in a session the driver accepted (§4): this section is about
the service being available, not about consent.

Android gives no app the right to switch an accessibility service on, a device owner included (§12.4): the
only way is `WRITE_SECURE_SETTINGS`, which adb alone grants. So there are two levels, both while the device is
enrolled and its Android can perform touches (7 and later):

1. **With `WRITE_SECURE_SETTINGS`** (the cable set-up grants it, see README): the app switches its service on
   at start and at enrolment, and again the moment it is switched off in the system settings. The driver
   cannot keep it off.
2. **Without it** (a QR set-up, the phones already on the road): the app cannot do it. While the service is off
   a full-screen step lies over the whole app: "Turn on remote help", one button that opens the system's
   accessibility settings. The text names the service as those settings list it: in the phone's language,
   which can differ from the app's (docs/30). Back does not close it. It goes away by itself when the service is on. After the
   driver was in the settings once and came back with the service still off, a second button "I cannot turn it
   on now" lets them into the app until its next start: a phone whose settings refuse must not keep a driver
   from their trip. Alarms and the wake-up call have their own screens and are never covered.

In both cases a change of the service's state is sent with a check-in at once (`accessibilityEnabled`, §3.2),
so the office's device page is right within seconds. Nothing changes in the API.

A device that is not enrolled is never asked and never switched.

### 4.4 The whole screen, never a single app (0.22.1, owner's decision 2026-12-28)

From Android 14 on the system's screen capture question offers "a single app" beside "the entire screen". A
driver who chose a single app gave the office one app's picture, and touches outside it went nowhere. The app
now asks with `MediaProjectionConfig.createConfigForDefaultDisplay()`: the choice is gone and the driver's "yes"
shares the whole screen. Older Android versions never had the choice.

The system's question itself stays: Android asks it once per session and no app, device owner included, may
answer it. The driver therefore still taps twice: Accept in the app, then the system's start button.

## 5. App update from DynamicONE (agreed 2026-12-03)

Intune no longer distributes the app to managed phones, so the office uploads each APK to
DynamicONE and the phone installs it by itself. Only the app's own package is ever installed.

### 5.1 Command `app.update` (needs device owner)

Payload:

```json
{
  "releaseId": "uuid",
  "versionCode": 5,
  "versionName": "0.4.0",
  "sizeBytes": 5254962,
  "sha256": "64 hex digits, upper or lower case"
}
```

The command lives for 24 hours. Device action, in this order:

1. Not device owner → `unsupported` / `not_device_owner` (until app 0.20.0; from then on see §5.4).
2. Missing or malformed payload → `failed` / `invalid_payload`.
3. Installed `versionCode` >= payload `versionCode` → `succeeded` / `already_installed`.
4. Free space below `sizeBytes` × 2 + 50 MB → `failed` / `no_space`.
5. Download (§5.2) into the app's cache directory. Any network or HTTP error → `failed` /
   `download_failed`. Delete the file on every exit path, with one exception from app 0.22.3 on:
   a download that lost its connection keeps the part it has (§5.2.1).
6. The file's length and SHA-256 must equal the payload → otherwise `failed` / `checksum_mismatch`.
7. `PackageInstaller` session: `MODE_FULL_INSTALL`, `setAppPackageName(own package)`,
   `setRequireUserAction(USER_ACTION_NOT_REQUIRED)` on API 31+, write the file, `commit` with a
   `PendingIntent` to an unexported receiver.
8. The result is **deferred**: a successful install replaces the process before anything can be
   posted.
   - Installer answers a failure → `failed` / `install_failed:{reason}` where reason is one of
     `aborted`, `blocked`, `conflict` (signature differs from the installed app), `incompatible`,
     `invalid`, `storage`, `failure`. `STATUS_PENDING_USER_ACTION` counts as `blocked` (the
     session is abandoned; a managed phone never shows an install prompt).
   - No answer within 5 minutes and the process is still alive → `failed` / `install_failed:timeout`.
   - After the update Android sends `MY_PACKAGE_REPLACED`; the app requests a check-in. The
     command comes back because it has no result yet. For an `app.update` command found in the
     ledger without a result and not waiting in this process: installed `versionCode` >= payload
     `versionCode` → `succeeded` / `installed`, otherwise `failed` / `interrupted`.

Only one `app.update` runs at a time; a second one arriving meanwhile answers `failed` / `busy`.

The download takes minutes on a slow network, so it never runs inside the check-in a push
started (§3.6, about 15 seconds): that check-in leaves an `app.update` it has not started
untouched and asks for the worker's check-in, which runs it. When the system stops a check-in
during steps 4–7, the command is forgotten and starts again with the next check-in; it is not
reported as `interrupted`. (Until 0.4.1 a published release failed with `interrupted` on every
phone the push reached, and only the server's retry six hours later installed it.)

### 5.2 `GET mdm/app-releases/{releaseId}/download` (device credential)

`200` with `Content-Type: application/vnd.android.package-archive` and `Content-Length`; the body
is the APK. `404 app_release_not_found` when the release does not exist or was removed. `401
device_not_enrolled` as everywhere. The download is streamed to disk, never held in memory.

#### 5.2.1 Continuing a download that broke off (app 0.22.3, 2026-12-29; backend work open)

Found 2026-12-29: two fully managed TomTom PRO 8275 tablets on mobile data (EDGE) answered
`download_failed` for 0.22.1 and 0.22.2, while the same tablet model on the office Wi-Fi installed
0.22.2 within minutes. About 34 MB does not arrive in one piece on such a connection, and every
attempt started at the first byte again.

What the app does from 0.22.3 on:

- The part of the file that arrived stays in the cache directory, next to a note of the SHA-256 it
  belongs to. It is deleted when another release is announced, when the finished file fails step 6,
  on any HTTP error (404, 401), on a disk error, and when the update is installed.
- With a part on the disk the request carries `Range: bytes=N-` (N = the part's length).
  - `206` with `Content-Range: bytes N-…` → the body is appended.
  - `200` → the whole file, written from the first byte (a server that does not know ranges).
  - `416` → the part is not a part of this file; the app asks again without `Range`.
  - `206` with another start than N → `download_failed`, nothing is kept.
- A lost connection is tried again inside the same command after 5 seconds, for as long as the tries
  bring new bytes: at most 20 tries, 3 in a row without a new byte. When a try leaves a shorter file
  than before (the server sent the whole file again), the app stops at once so that it does not
  spend the SIM's data on the same first bytes. The answer is then `download_failed` as before and
  the part waits for the command's next delivery.
- Step 4 counts only what is still missing: (`sizeBytes` − part) + `sizeBytes` + 50 MB.
- Step 6 is unchanged, so a damaged part can never be installed.

**Backend work (not started; without it nothing is continued and every attempt still starts at the
first byte):** `GET mdm/app-releases/{releaseId}/download` answers a request with
`Range: bytes=N-` (0 < N < file size) with `206`, `Content-Range: bytes N-{size-1}/{size}`,
`Content-Length: size − N` and the file from byte N on; N >= file size → `416` with
`Content-Range: bytes */{size}`; no `Range` header → `200` as today. `Accept-Ranges: bytes` on the
`200` is welcome and not needed. Only this single form of range is used.

An app older than 0.22.3 never sends `Range`, and it is such an app that has to download 0.22.3:
a device that cannot get a whole file through today needs Wi-Fi (or a cable) once more.

Not verified on a device: the retry and the continued download were only run in tests.

### 5.3 What the office sees

The check-in already reports `appVersion` / `appVersionCode`, so the office knows when the
update arrived. A debug build can only be replaced by a debug build signed with the same key,
a release build by a release build: a mismatch ends in `install_failed:conflict`.

### 5.4 A device that is not device owner: the driver confirms (app 0.20.0, proposed 2026-12-27)

The Webfleet PRO 8475 tablets (Android 9) cannot be made device owner: their firmware keeps a
second user that cannot be removed. They are enrolled with "Limited" control, and until 0.20.0
they answered `app.update` with `unsupported` / `not_device_owner`, so every new version had to
be installed over a cable.

From 0.20.0 (versionCode 43) step 1 of §5.1 no longer applies. A device that is not device
owner runs steps 2–7 the same way; Android then does not install the session by itself but
answers `STATUS_PENDING_USER_ACTION` with its own question ("Do you want to install an update
to this app?"). The app:

- until 0.25.0: shows one notification that stays ("Update ready · Tap here, then choose
  Install"); a tap opens the system's question, nothing opens by itself;
- from 0.25.0 (versionCode 55, owner decision 2026-12-31: the notification alone was too easy to
  miss): opens "Update ready" on the **whole screen**, over whatever app is in front, with one
  dominant action "Update now" (opens the system's question) and "Later". After "Later" (or the
  back key) the screen comes back every 30 minutes while the command lives. The notification
  stays as before and opens the same screen; on Android 10+ it is all the driver gets when the
  system does not let the screen open from the background. The screen closes by itself when the
  installer answered or the command's life ended. Nothing changes for the server;
- keeps the session and the downloaded file and waits for the driver **as long as the command
  lives** (`expiresAt`, 24 hours when the server gives none) instead of five minutes;
- the driver chooses Install → the result is the one of §5.1 step 8 (`succeeded` /
  `installed` after the new version's first check-in);
- the driver chooses Cancel → `failed` / `install_failed:aborted`;
- no answer until the command's life ends → `failed` / `install_failed:not_confirmed`, the
  session is abandoned and the notification goes;
- the process died while it waited: the command comes back with the next check-in without a
  result, and the app asks again from the file it kept (no second download; sessions an earlier
  process left are abandoned). If the command's life is over by then → `not_confirmed`.

The first time, Android asks the driver to allow DynamicONE to install apps ("install unknown
apps" on Android 8+, "unknown sources" before): one more screen, once per device. The app holds
`REQUEST_INSTALL_PACKAGES` for this. On a device owner nothing changes.

**Needed from the backend (not built):**

1. Send `app.update` to devices that are not device owner when their reported
   `appVersionCode` is 43 or higher: the "Install on this phone" button on the device page and
   the release's publishing. Older versions on such devices still answer `not_device_owner`.
2. While such a command has no result, the office should read "Waiting for the driver to
   confirm" rather than "Waiting for the device", and `install_failed:not_confirmed` /
   `install_failed:aborted` should read as "the driver did not confirm" / "the driver declined".
3. A release published to the fleet reaches these devices as one command that lives 24 hours;
   whether it is sent again after `not_confirmed` is the server's retry rule (§5.1), unchanged.

## 6. Mobile data, wallpaper and location (agreed 2026-12-03, app 0.4.0)

Everything here needs device owner; a phone that is not device owner ignores the fields and
reports nothing for them, except the wallpaper image itself (§6.3, app 0.27.2). All of it is evaluated at **every** check-in, not only when
`policy.version` changes.

### 6.1 New policy fields (check-in response, `policy`)

```json
{
  "blockDataRoaming": false,
  "blockWallpaperChange": true,
  "restrictMobileData": false,
  "mobileDataLimitMb": 5000,
  "dataPeriodStart": "2026-12-01T00:00:00+01:00",
  "dataAllowedPackages": ["com.whatsapp", "com.whatsapp.w4b", "com.google.android.apps.maps"],
  "trackLocation": true,
  "wallpaper": { "id": "uuid", "sha256": "64 hex digits", "sizeBytes": 412345 }
}
```

Every field may be missing (an older server): missing booleans are false, the rest null/empty.

| field | device action |
|---|---|
| `blockDataRoaming` | `DISALLOW_DATA_ROAMING` |
| `blockWallpaperChange` | `DISALLOW_SET_WALLPAPER` (set after the company wallpaper is applied) |
| `restrictMobileData`, `mobileDataLimitMb` | see §6.2 |
| `trackLocation` | see §6.4 |
| `wallpaper` | see §6.3; `null` = leave the wallpaper alone |

### 6.2 Mobile data

Usage = received + sent bytes on mobile networks since `dataPeriodStart` (the first day of the
month, office time), from `NetworkStatsManager.querySummaryForDevice(TYPE_MOBILE, null, start, now)`
(a device owner needs no extra permission). Reported in megabytes (1 MB = 1 048 576 bytes).

Mobile data is **restricted** when `restrictMobileData` is true, or `mobileDataLimitMb` is not
null and usage >= the limit. Restricted means
`DevicePolicyManager.setMeteredDataDisabledPackages(admin, packages)` with every installed package
that has a launcher activity, except the app itself and `dataAllowedPackages`. Not restricted
means the same call with an empty list. Wi-Fi is never touched. The call is made only when the
wanted state or the package list changed. Between check-ins the app does not watch the counter;
the check-in interval (15 minutes) is the precision of the quota.

### 6.3 Wallpaper

When `wallpaper.id` differs from the id the phone applied last: download
`GET mdm/wallpapers/{id}` (device credential; `200` JPEG or PNG with `Content-Length`,
`404 wallpaper_not_found`), check length and SHA-256, then
`WallpaperManager.setBitmap(bitmap, null, true, FLAG_SYSTEM or FLAG_LOCK)` and remember the id.
The bitmap is decoded no larger than twice the screen's longest side. A failure is retried at
the next check-in; nothing is reported except `wallpaperIdApplied`.

Since app 0.27.2 a phone or tablet that is **not device owner** ("Limited" control) sets the
wallpaper too and reports `wallpaperIdApplied`: setting a wallpaper needs only the
`SET_WALLPAPER` permission. `blockWallpaperChange` stays device owner only, so on such a device
the driver can change the wallpaper; the company one comes back only when the office sets a new
one (a new `wallpaper.id`). Nothing changes for the server: it already names the wallpaper in
the policy of every device and stores the reported id.

### 6.4 Location

A permission the app already holds is not granted again, and location that is on is not switched on again
(0.17.1): Android 12+ shows the driver an "IT admin allowed location access" notice with every grant, and the
app prepares location at every check-in.

When `trackLocation` is true the app grants itself `ACCESS_FINE_LOCATION`,
`ACCESS_COARSE_LOCATION` and `ACCESS_BACKGROUND_LOCATION` with `setPermissionGrantState`, turns
location on with `setLocationEnabled(admin, true)` (API 30+), and sends the best position it can
get with every check-in: `LocationManager.getCurrentLocation` (API 30+, up to 10 seconds), else
the newest `getLastKnownLocation` of the enabled providers. No Play Services dependency. When
`trackLocation` is false no position is read or sent. Only the last position is kept by the
server; there is no track.

Command `locate` (payload none, needs device owner): a fresh fix (up to 20 seconds), then a
check-in that carries it, then the result: `succeeded`; `failed` / `no_fix`; `unsupported` /
`location_off` when `trackLocation` is false; `unsupported` / `not_device_owner`.

### 6.5 New check-in request fields

```json
{
  "mobileDataPeriodMb": 1234,
  "mobileDataPeriodStart": "2026-12-01T00:00:00+01:00",
  "mobileDataRestricted": false,
  "wallpaperIdApplied": "uuid or null",
  "location": { "lat": 54.5189, "lon": 18.5305, "accuracyM": 12.5, "at": "2026-12-03T14:05:00Z" }
}
```

`mobileDataPeriodStart` echoes the `dataPeriodStart` the figure was measured from (the last
policy the phone holds); both are null until a policy with `dataPeriodStart` arrived. `location`
is null when tracking is off or no position is known.

## 7. Not in this phase

A location track, kiosk mode, password reset. QR set-up is §12. Over a cable the test phone is made device owner with
`adb shell dpm set-device-owner com.dynamictransport.dynamicone/.core.mdm.DeviceOwnerReceiver`.

## 8. App control (agreed 2026-12-08, app 0.5.0)

The office decides which apps a driver sees. Apps are only **hidden**
(`DevicePolicyManager.setApplicationHidden`), never uninstalled: data stays and an app comes back at
once. Device owner only; a phone that is not device owner sends no `appsHash` and hides nothing.

### 8.1 Check-in

Request: `"appsHash": "32 hex digits"`, the fingerprint of the app list of §8.2 without icons
(SHA-256 of the sorted `package|label|system|hidden|protected` lines, first 32 hex digits).

Response: `"reportApps": true` when the server does not hold a list with that fingerprint, and in
`policy`:

```json
{ "appControl": { "visiblePackages": ["com.dynamictransport.dynamicone", "de.dkv.app"] } }
```

`appControl` null or missing = app control is off: every app the phone hid is shown again.
Evaluated at every check-in, like §6.

### 8.2 `POST mdm/apps` (device credential)

Sent when the check-in answered `reportApps`, and after a check-in that hid or showed an app.

```json
{
  "hash": "the appsHash of the same list",
  "apps": [
    { "packageName": "com.google.android.youtube", "label": "YouTube", "system": true,
      "hidden": false, "protected": false, "icon": "base64 PNG, 64×64, or null" }
  ]
}
```

`204`. `400 validation_failed` for more than 400 apps, a malformed package name or a repeated one.
The apps are those with a launcher activity (`MATCH_UNINSTALLED_PACKAGES`, so hidden ones are
listed too, but only with `FLAG_INSTALLED`), plus the apps this app hid. Labels are cut at 120
characters. A failed send is not retried by itself: the next check-in asks again.

### 8.3 Applying

Hidden = every listed app − `visiblePackages` − protected apps. **Protected** (never hidden): the
app itself, every home screen app (`CATEGORY_HOME`), the default dialer, `com.android.systemui` and,
since app 0.27.1, the apps that hold pages of the phone's own settings: `com.miui.securitycenter`
(Xiaomi "Security"). On Xiaomi the "Data roaming" row of the mobile network page opens a page of that
app; while it was hidden the row found nothing, the phone's settings closed and roaming could not be
switched on (seen on a Redmi 24040RN64Y, Android 16, 2027-01-01). Such an app is reported with
`protected: true`, so the office's list shows it as always visible.
Only apps whose hidden state differs are touched. The packages hidden now are stored on the phone
(they outlive the enrolment) so they can be shown again. On retirement (`401 device_not_enrolled`)
every hidden app is shown again. A newly installed app is hidden at the next check-in.

## 9. Trailer tags (agreed 2026-12-17, app 0.8.0)

Teltonika EYE Beacon and EYE Sensor tags sit on the trailer chassis. They have no GPS: they only
advertise over Bluetooth. A managed phone or tablet in the cab hears them and tells the office,
with its own position; the office reads the packet and decides what it means. Server side:
`docs/95_TrailerBeacons.md` in the DynamicONE repository.

### 9.1 Policy

`policy.beaconScan` (boolean, missing = false), evaluated at every check-in like §6. True: a
**device owner** grants itself the location permissions of §6.4 and, on Android 12+, `BLUETOOTH_SCAN`,
turns the phone's location setting on (Android gives no scan results without these) and starts
listening. This does not share the phone's position: that stays with `trackLocation`. False, or the device is retired: the scan stops and what
was heard but not sent is dropped. A phone that is not device owner never listens. The value is
stored, so the scan is started again when the app's process starts after a restart of the phone.

Listening is the system's scanner with a `PendingIntent` (`SCAN_MODE_BALANCED`): it runs while the
app's process is gone and the screen is off, and needs no foreground service or notification.
Three filters name what a Teltonika tag can send: manufacturer data of Teltonika (`0x089A`, EYE
Sensor), the Eddystone service (`0xFEAA`, the tags' default) and iBeacon. Of what matches, only a
Teltonika tag is kept: address block `7C:D9:F4`, or Teltonika manufacturer data in the packet.
A phone with Bluetooth switched off hears nothing; the app does not switch it on.

### 9.2 `POST mdm/beacons` (device credential)

```json
{
  "position": { "lat": 52.1935, "lon": 20.93887, "accuracyM": 8.0, "speedKmh": 43.2, "at": "2026-12-17T10:15:30Z" },
  "sightings": [
    { "mac": "7C:D9:F4:16:CB:4F", "rssi": -58, "at": "2026-12-17T10:15:28Z", "data": "0201061AFF4C00…" }
  ]
}
```

`204`. `400 validation_failed` for more than 60 sightings or a malformed one.

- One report is one listening window. 30 seconds after the first tag is heard, the newest hearing
  of each tag (at most 60 tags) goes into one report; tags heard while a report waits join it.
- `position`: only while `trackLocation` (§6.4) is on. A fresh fix is read for it (8 seconds at
  most), otherwise the last known one; `speedKmh` when the fix has a speed. Null without a fix.
- `data`: the scan record (advertisement, then scan response) as upper-case hex, cut after its
  last complete field, at most 62 bytes; null when empty. The phone does not interpret it.
- The report is written to a file before it is sent, with the position of the hearing. Without
  network it waits there (the newest 300 reports are kept) and goes out, oldest first, with the next
  hearing or check-in. A report the server refuses is dropped so it cannot block the others.
- While a tag stays near, this is a report every 30 to 45 seconds.

What the office does with it for the driver: the trailers heard near a truck are offered first when the
driver confirms the trailer of a trip (docs/20, "Yakında duyulan şase"). The app itself does not connect the
two: it never learns which tag is on which trailer.

## 10. App install block (proposed 2026-12-24; the app side is built, the backend is not)

The office can forbid every installation on a managed phone: Google Play, Galaxy Store, an APK from
the browser or a file, `adb install`. Device owner only; a phone that is not device owner ignores
the field.

### 10.1 New policy field (check-in response, `policy`)

```json
{ "blockAppInstall": true }
```

Missing (an older server) = false. Device action: `DISALLOW_INSTALL_APPS` through
`addUserRestriction` / `clearUserRestriction`, set with the restrictions of §3.5 at every check-in
and counted for `policyVersionApplied` like them. On retirement it is lifted with the others.

`blockUnknownSources` (§3.5) stays a field of its own: it covers only APKs from outside a store.
App control (§8) stays too: it decides what the driver sees, this field decides what can arrive.

### 10.2 What the restriction also stops

Android applies it to every installer on the phone, updates included:

- Apps already on the phone are no longer updated by Play or Galaxy Store (TomTom, WhatsApp, the
  browser, Android System WebView, Google Play services). To update them the office switches
  `blockAppInstall` off for that phone, waits for the updates and switches it on again.
- The device owner itself is held to it: a `PackageInstaller` session is refused while the
  restriction is set.

### 10.3 The app's own update (§5.1)

Step 7 of §5.1 becomes: clear `DISALLOW_INSTALL_APPS`, then create and commit the session. The
restriction is put back

- when the installer answered a failure, when the 5 minute wait ended or when the session could not
  be created, in the same process;
- after a successful install by the first check-in of the new version (`MY_PACKAGE_REPLACED` asks
  for one at once), because the install replaced the process.

While the installer works, a check-in does not put the restriction back. During that time, seconds
on a normal install and 5 minutes at most, other installations are possible; unknown sources stay
blocked by §3.5. A process that died during the wait leaves the phone open until its next check-in
(15 minutes at most).

### 10.4 Backend work

- `MdmPolicy.blockAppInstall` (boolean) in the check-in response, per device or in the fleet's
  default policy like the other restrictions; a change raises `policy.version`.
- A switch on the device page (DeviceManagement) and in the default policy.
- No new endpoint, no new check-in request field.

### 10.5 Not verified on a device

The app side is covered by JVM tests only. To check on a managed phone once the server sends the
field: Play and Galaxy Store refuse an installation; `app.update` still installs and the
restriction is back afterwards (`adb shell dumpsys device_policy`, user restrictions of the
device owner); whether Play still updates its own components while the restriction is set.

## 11. Removing an app (proposed 2026-12-24; the app side is built, the backend is not)

The office removes one app from a managed phone, with its data. This is the counterpart of §8:
hiding keeps the app and its data, removing does not, and a removed app does not come back by
itself. Together with §10 the driver cannot install it again.

### 11.1 Command `app.uninstall` (needs device owner)

Payload:

```json
{ "packageName": "com.whatsapp" }
```

Device action, in this order:

1. Not device owner → `unsupported` / `not_device_owner`.
2. Missing or malformed `packageName` (not a dotted Java package name, longer than 255
   characters) → `failed` / `invalid_payload`.
3. A protected app of §8.3 (the app itself, a home screen app, the default dialer,
   `com.android.systemui`) → `failed` / `protected`.
4. Not on the phone → `succeeded` / `not_installed`. The phone sees the apps of the list of §8.2
   (those with a launcher activity); a package outside that list also answers `not_installed`.
5. An app that came with the phone (`FLAG_SYSTEM`, also when it was updated since) → `failed` /
   `system_app`. Android does not remove those; hide them with §8.
6. An app hidden by §8 is shown first, then `PackageInstaller.uninstall(packageName, sender)` with
   a `PendingIntent` to an unexported receiver. A device owner is not asked to confirm. The command
   waits for the answer, 60 seconds at most:
   - success → `succeeded` / `uninstalled`;
   - failure → `failed` / `uninstall_failed:{reason}` where reason is one of `aborted`, `blocked`
     (also a prompt for the driver), `conflict`, `failure`;
   - no answer → `failed` / `uninstall_failed:timeout`.

Like `app.update`, the command does not run inside the check-in a push started (§3.6): that
check-in asks for the worker's check-in, which runs it. A process that ended during the wait
answers at the next check-in from what the phone shows: the package is gone → `succeeded` /
`uninstalled`, otherwise `failed` / `interrupted`. Nothing is removed a second time.

### 11.2 What the office sees

The finished command is followed by a check-in (§3.2) whose `appsHash` no longer contains the app,
so the server asks for the list (`reportApps`) and the app disappears from the device page.

### 11.3 Backend work

- Command type `app.uninstall` with `packageName`; the command lives for 24 hours like
  `app.update`.
- A "Remove" button per app on the device page, only for apps with `system: false` and
  `protected: false` in the list of §8.2, behind a confirmation that names the app and says its
  data on the phone is lost.
- No new endpoint, no new check-in field.

### 11.4 Not verified on a device

JVM tests only. To check on a managed phone once the server sends the command: an installed app
and an app hidden by §8 are both removed without a prompt; a preinstalled app answers
`system_app`.

## 12. QR set-up of a factory-reset phone (agreed 2026-12-24, app 0.11.0)

A reset phone is prepared without a cable and without adb. On the first screen of Android's set-up six taps
open a QR reader; the office shows the code on DynamicONE's QR set-up page (server:
`docs/91_DeviceManagement.md`, "QR set-up of a factory-reset phone"). Android joins the Wi-Fi from the code,
downloads this app, checks the file's SHA-256, installs it and makes it device owner.

### 12.1 What the app does

`core/mdm/ProvisioningActivity` is opened by the system only (`BIND_DEVICE_ADMIN`), twice:

1. `android.app.action.GET_PROVISIONING_MODE` → `RESULT_OK` with `EXTRA_PROVISIONING_MODE =
   PROVISIONING_MODE_FULLY_MANAGED_DEVICE`; the admin extras bundle is handed on unchanged.
2. `android.app.action.ADMIN_POLICY_COMPLIANCE` → the app is device owner now. It reads `enrollmentCode` from
   `EXTRA_PROVISIONING_ADMIN_EXTRAS_BUNDLE`, stores it and enrols with it (§3.1, the same call as a typed
   code). It shows one screen, "Setting up this phone", tries for at most 45 seconds and ends with `RESULT_OK`.

Both actions must be in the manifest: Android 12+ refuses a device owner app without them and wipes the phone.
Every path answers `RESULT_OK`, also when the enrolment failed: anything else makes Android reset the phone
again. `ACTION_PROFILE_PROVISIONING_COMPLETE` is not sent in this flow and is not used.

### 12.2 When the enrolment does not get through

The code stays in the device management file (`PendingEnrollmentStore`). `ProvisioningEnrollWorker` tries
again when there is a network (30 seconds linear back-off), and so does every start of the app. The code is
dropped when the server refuses it (`404`/`400`) or when it is older than 60 minutes; the phone is then
enrolled with a typed code as before. A phone that is enrolled already only forgets the code.

### 12.3 The QR code (written by the server)

| key (`android.app.extra.` …) | value |
|---|---|
| `PROVISIONING_DEVICE_ADMIN_COMPONENT_NAME` | `com.dynamictransport.dynamicone/com.dynamictransport.dynamicone.core.mdm.DeviceOwnerReceiver`; the class must not move |
| `PROVISIONING_DEVICE_ADMIN_PACKAGE_DOWNLOAD_LOCATION` | the APK on the DynamicONE server, no credential |
| `PROVISIONING_DEVICE_ADMIN_PACKAGE_CHECKSUM` | SHA-256 of the APK file, URL-safe base64 |
| `PROVISIONING_LEAVE_ALL_SYSTEM_APPS_ENABLED` | `true` |
| `PROVISIONING_WIFI_SSID` / `_WIFI_PASSWORD` / `_WIFI_SECURITY_TYPE` | optional |
| `PROVISIONING_ADMIN_EXTRAS_BUNDLE` | `{ "enrollmentCode": "K7Q2-M9XD" }` (`ProvisioningExtras.ENROLLMENT_CODE`) |

The APK must be built with `gradlew assembleDebug` (or a signed release): a build installed from Android
Studio's Run button is test-only and the set-up refuses it. The signing key decides which later updates the
phone accepts (§5.3), as with a cable install.

### 12.4 What stays manual

The accessibility service of §4.2. A device owner cannot switch it on for itself: `setSecureSetting` accepts
`DEFAULT_INPUT_METHOD`, `SKIP_FIRST_USE_HINTS`, `INSTALL_NON_MARKET_APPS` and `LOCATION_MODE` only,
`setPermissionGrantState` grants runtime permissions only, and `WRITE_SECURE_SETTINGS` is given by adb alone.
After a QR set-up it is turned on once by hand: Settings > Accessibility > DynamicONE remote help. The app's
device management screen has the button that opens that settings page. Everything else of the cable set-up
(device owner, the owner's own runtime permissions, enrolment) needs no hands.

## 13. Phone set-up after enrolment (2026-12-25, app 0.12.0; backend built in DynamicONE PR #1172, `docs/91_DeviceManagement.md` "Phone set-up")

After a phone is taken into management (§3.1, §12) somebody still prepared it by hand: a Google account,
WhatsApp, Conroo and Passify, and removing what does not belong on it. This section is what of that the phone
does by itself, and what a person still does:

| step | who does it | how |
|---|---|---|
| installing WhatsApp, Conroo, Passify, … | the phone, no hands | `app.install` (§13.1), one command per app |
| removing apps that do not belong on the phone | the phone, no hands | `apps.removeUnlisted` (§13.2); apps that came with the phone are hidden by §8 |
| Google account | a person types the password; the app opens the screen, names the account and tells the office | §13.3 |
| WhatsApp number, sign-in to Conroo / Passify | a person; the app shows the step and opens the app | §13.3 |

**What Android does not allow, for any app, device owner included:** adding a Google account with its password
without a person (there is no API for it, and a password must not travel through the server or the app:
`CLAUDE.md` §8), and confirming a WhatsApp number (the SMS code is typed in WhatsApp itself).

Nothing in this section names an app: packages and lists come from the office.

### 13.1 Command `app.install` (needs device owner)

Another app's APK, uploaded by the office, is installed without a prompt. Managed Google Play is not used: the
app is a device owner of its own, without an EMM registration.

Payload:

```json
{
  "packageId": "3d5e7a90-1b2c-4d3e-8f40-51a6b7c8d9e0",
  "packageName": "com.whatsapp",
  "versionCode": 250,
  "versionName": "2.26.50.7",
  "sizeBytes": 98214400,
  "sha256": "64 hex digits",
  "format": "apks"
}
```

`format` (2026-12-27, app 0.17.0) says what the download is. Absent or `apk`: one APK, the whole app. `apks`: an
app its maker ships in several files (a base APK and its split APKs, as Google Play hands most apps out), packed
into one archive:

- a zip whose entries are the APK files and nothing else: no folders, every name `[A-Za-z0-9][A-Za-z0-9._-]*.apk`
  (at most 104 characters), no name twice (case ignored), 1 to 64 entries, none empty;
- the entries are stored, not compressed, so the files together are never larger than the archive;
- `sizeBytes` and `sha256` are those of the archive. `versionCode` is the app's.

The backend sends `apks` only to a device whose DynamicONE is 0.17.0 (38) or newer: an older one would hand the
archive to the installer as if it were an APK and answer `install_failed:invalid`.

Device action, in this order:

1. Not device owner → `unsupported` / `not_device_owner`.
2. A missing or malformed field (`packageId` not a uuid, `packageName` not a dotted Java package name,
   `versionCode` or `sizeBytes` not positive, `sha256` not 64 hex digits, a `format` other than `apk` and `apks`)
   → `failed` / `invalid_payload`. `versionName` is for people; the phone does not read it.
3. `packageName` is the app itself → `failed` / `protected`. Its own update is `app.update` (§5.1).
4. The package is on the phone in `versionCode` or newer → `succeeded` / `already_installed`. Nothing is
   downloaded.
5. Less free space than twice `sizeBytes` plus 50 MB → `failed` / `no_space`.
6. `GET mdm/app-packages/{packageId}/download` (§13.4) into the app's cache → on any failure `failed` /
   `download_failed`.
7. The file is not `sizeBytes` long or its SHA-256 is not `sha256` → `failed` / `checksum_mismatch`.
8. With `format` = `apks` the archive is opened; one that is not what the list above says → `failed` /
   `install_failed:invalid`, and nothing reaches the installer.
   The install block of §10 is lifted, the file (with `apks`: every file of the archive, in one session) goes to
   `PackageInstaller` as a full install of `packageName` (the installer refuses a file of another package, and
   takes the parts together or not at all), and the command waits for the answer, 5 minutes at most:
   - success → `succeeded` / `installed`;
   - failure → `failed` / `install_failed:{reason}` with the reasons of §5.1 (`aborted`, `blocked`, `conflict`,
     `incompatible`, `invalid`, `storage`, `failure`); a prompt for the driver counts as `blocked` and its
     session is dropped;
   - no answer → `failed` / `install_failed:timeout`, the session is dropped.
   The install block is back when the installation ended, whatever its outcome. The downloaded file is deleted.

Like `app.update`, the command does not run inside the check-in a push started (§3.6). A process that ended
during the wait answers at the next check-in from what the phone shows: the package is there in `versionCode`
or newer → `succeeded` / `installed`, otherwise `failed` / `interrupted`. Nothing is installed twice; the
office sends a new command to try again.

Limits the office has to know:

- An app that its maker ships as split packages is installed with `format` = `apks` (app 0.17.0). The office
  uploads the files as they are on a phone that has the app (`adb shell pm path <package>`, then `adb pull`).
  The split files fit that phone: its processor (`arm64_v8a`), its screen density and its languages. Another
  phone takes them when its processor is the same; a missing density or language split only costs sharper
  pictures or a translation. A phone with another processor answers `install_failed:incompatible`.
- Such an app is large (Zoom about 300 MB). The download runs inside the check-in's background work, which
  Android may stop after ten minutes: on a slow connection the command ends `interrupted` and is sent again.
  Nothing chooses Wi-Fi: the phone downloads over whatever connection it has.
- An update of such an app is a new upload and a new command: with §10 on, Google Play updates nothing.
- An installed app that is not in the list of §8 (`visiblePackages`) is hidden by the next check-in: add it to
  the visible apps first.
- The office must have the right to hand the APK out. WhatsApp offers its APK on its own website; for an app
  that is published in Google Play only, its maker has to be asked for the file.

### 13.2 Command `apps.removeUnlisted` (needs device owner)

Every app with a home-screen icon that did not come with the phone and is not on the office's list is removed,
with its data.

Payload (a flat text, like every payload of §3.4):

```json
{ "keepPackages": "com.whatsapp,de.example.conroo,com.tomtom.gplay.navapp.gofleet" }
```

Device action:

1. Not device owner → `unsupported` / `not_device_owner`.
2. `keepPackages` missing, empty, longer than 200 names or holding something that is not a package name →
   `failed` / `invalid_payload`. A mistake in the list never empties a phone.
3. Among the apps of the list of §8.2, every one that is removable (§11.1 step 5: not `FLAG_SYSTEM`), not in
   `keepPackages` and not protected (§8.3: the app itself, home screen, dialer, system UI) is removed as in
   §11.1 step 6, one after the other, each waiting 60 seconds at most.
4. All removed → `succeeded` / `removed:{n}` (`removed:0` when there was nothing to remove). Otherwise `failed` /
   `removed:{n};failed:{package},{package}` — the apps that are still there.

It runs like `app.uninstall` (not inside a push's check-in). A process that ended meanwhile answers `failed` /
`interrupted`; sending the command again is harmless, it removes what is still there.

Apps that came with the phone cannot be removed by anybody. They are hidden with §8: the set-up of a phone is
`appControl.visiblePackages` (hide) plus this command (remove) with the same list.

### 13.3 The steps a person does: `policy.setup`

New policy field (check-in response, `policy`), `null` or missing = no steps:

```json
"setup": {
  "googleAccount": "dyna16_pz2c166@dynamictransport.pl",
  "apps": ["com.whatsapp", "de.example.conroo"]
}
```

| field | meaning |
|---|---|
| `googleAccount` | the account the office expects on this phone, `null` for none. A name only, never a password. |
| `apps` | packages a person opens once to finish them (a number to confirm, a sign-in); at most 20 |

The app keeps the field of the last policy and shows a card "Phone set-up" on its device management screen
(the screen that also has the accessibility step of §12.4), device owner or not:

- **Google account.** The card names the expected account and has the button "Add Google account". It opens
  the system's own screens (`AccountManager.addAccount("com.google", …)`); the password is typed there and never
  reaches the app. When the screens close with an account, the app stores its name and the card shows it as
  done.
- **Apps.** One row per package: "Installed. Open it once…" with a button that opens the app, or "Not on the
  phone yet. The office sends it." The app does not know whether a WhatsApp number was confirmed.

New check-in request field:

| field | type | meaning |
|---|---|---|
| `googleAccountAdded` | string, nullable | the name of the Google account that was added with the card's button; `null` (left out) until then |

The app checks in right after an account was added. What the field does **not** say: an account added in the
phone's settings, not with the card's button, is unknown to the app (Android shows other apps' accounts to no
app without the contacts permission, which this app does not ask for), and so is an account that was removed
later. Whether the named apps are installed the office already sees in the list of §8.2.

### 13.4 `GET mdm/app-packages/{packageId}/download` (device credential)

`200` with the APK as `application/vnd.android.package-archive` and `Content-Length`, as §5.2. `404`
`app_package_not_found` when the upload was removed, `401` `device_not_enrolled` as everywhere.

### 13.5 What the backend does (DynamicONE PR #1172, `docs/91_DeviceManagement.md` "Phone set-up")

- **Other apps**: `/DeviceManagement` → *Other apps*: upload of an APK that is not the driver app, with the name
  the office gives it. Stored with the app builds (same table and blob store) but never offered as an update.
  *Install at set-up* marks a package.
- **`app.install`** from the device page (*Install on this device*, *Run the set-up again*), 24 hours like
  `app.update`. A phone gets the *install at set-up* apps by itself, once, at its first check-in as device owner
  after it was enrolled; phones enrolled before this are left alone.
- **`apps.removeUnlisted`** only from the device page, behind a confirmation that lists what goes, and only while
  app control (§8) is on. `keepPackages` = the device's visible apps + every uploaded other app + the driver app.
  It is never sent by itself.
- **`policy.setup.googleAccount`**: what the office typed on the device page, else the account of the device's
  truck, `{company code}_{plate}@dynamictransport.pl` in lower case (every truck has such a Google Workspace
  account; they ask for a screen lock when added). No truck and nothing typed = `null`.
- **`policy.setup.apps`**: the *install at set-up* packages plus every app on the shared driver-device list (§8)
  that does not come with the phone, so an app installed by hand from Play (Conroo, Passify) is a step too.
- **Check-in**: `googleAccountAdded` is stored and shown on the device page.
- Endpoint §13.4. Uploaded other apps are always part of `policy.appControl.visiblePackages`.

### 13.6 Default contacts: `policy.contacts` (2026-12-25, app 0.13.0; backend in DynamicONE PR #1172)

Owner request: the office's phone numbers are in the phone's contacts without anybody typing them.

```json
"policy": { "contacts": [ { "id": "6f1c…", "name": "Dynamic Transport Office", "phone": "+48 61 000 00 00" } ] }
```

- `contacts` missing or `null`: the office does not manage contacts; the phone's are left alone. An array, also an
  empty one, is the whole list: at most 50 entries, `id` up to 64 characters (stable per contact), `name` up to
  100, `phone` a number that can be dialled (`+`, digits, blanks, `-`, `/`, brackets; up to 30 characters). An
  entry that breaks a rule is left out, the rest is used.
- Device owner only: the app grants itself `READ_CONTACTS` and `WRITE_CONTACTS`; a phone without the role does
  nothing and the driver is never asked.
- The app writes each contact to the phone's own contact storage (no account), so it is there with or without a
  Google account and is not uploaded to one. It remembers the row it wrote per `id`.
- At every check-in the list is brought in line: a new entry is added, a changed one rewritten, one taken off the
  list removed, one the driver deleted put back. Only rows the app wrote are ever touched; the driver's own
  contacts are not read, changed or removed. Retiring the device removes the app's contacts.
- Names and numbers are personal data: not logged by the app, and the server keeps them out of audit details.
- Nothing is reported back; the office sees no "applied" state (possible later with a list version).
- Backend: one list for all phones and tablets, edited on `/DeviceManagement` → *Default contacts* (name + number,
  add / remove), sent as `policy.contacts` at every check-in (`null` for a wall screen or PC); changing it wakes
  the phones. The number starts with a digit or `+`.

### 13.7 Not verified on a device

JVM tests only (`AppInstallTest`, `AppUninstallTest`, `MdmApiContractTest`, `DeviceManagementRepositoryTest`,
`DeviceManagementViewModelTest`, `DeviceManagementScreensTest`). Nothing of this section ran on a phone: the
backend was not live when the app side was written. To check on a managed phone:

- `app.install` of a real WhatsApp APK installs without a prompt, also with §10 and `blockUnknownSources` on;
- `apps.removeUnlisted` on a vendor's phone (Hammer, Samsung): which preloaded apps count as removable;
- default contacts (§13.6): the silent permission grant, where a vendor's contacts app files an account-less
  contact (Samsung keeps a "Phone" storage of its own), and whether it shows in the dialler;
- the "Add Google account" button opens Google's screens from the app on a device-owner phone and returns the
  account's name; Google Play then works with that account while §10 is off;
- a Google Workspace account asks for a screen lock before it can be used (seen 2026-12-24); a plain Gmail
  account was not tried.

## 14. Hotspot block (2026-12-25)

Owner decision (2026-12-25): managed phones and tablets must not share their internet; the office
allows it per device on the panel when it is needed.

### 14.1 New policy field (check-in response, `policy`)

```json
{ "blockTethering": true }
```

Missing (an older server) = false. Device action: `DISALLOW_CONFIG_TETHERING`, set with the
restrictions of §3.5 at every check-in and counted for `policyVersionApplied` like them; lifted on
retirement with the others. Device owner only. It covers the Wi-Fi hotspot and USB and Bluetooth
internet sharing; Android switches off a hotspot that is on when the restriction arrives, and the
driver cannot open the setting.

### 14.2 Backend

- `ManagedDevice.BlockTethering` (boolean, default true, the devices already enrolled included).
  `policy.blockTethering` carries it; the office clears it for one device to allow the hotspot
  there, and a change raises `policy.version`.
- A checkbox "Block the hotspot (internet sharing)" among the restrictions on the device page.
- Backend PR #1176 (merged 2026-12-26).
- No new endpoint, no new check-in request field.

### 14.3 Not verified on a device

Nothing here was seen on a phone or tablet: that an active hotspot is switched off, and how the
Webfleet PRO X and the Hammer phones show the blocked setting.

## 15. SIM card (proposed 2026-12-27; the app side is built in 0.16.0, the backend is not)

Owner request (2026-12-27): the office wants to know when the SIM card is taken out of a managed
phone. Every enrolled device reports its SIM slots, device owner or not; a device without a SIM slot
reports nothing.

A phone without its SIM usually has no network. The app therefore writes a change down on the phone
first and sends it with the next check-in that gets through (Wi-Fi, or the card being back). Until
then the office sees only that the device is silent: see §15.4.

### 15.1 New check-in request field

```json
{
  "sim": {
    "slots": [
      { "slot": 0, "state": "present | absent | locked", "carrier": "Orange", "iccid": "8948011234567890123" },
      { "slot": 1, "state": "absent" }
    ],
    "events": [
      { "id": "uuid", "slot": 0, "change": "removed | inserted | changed", "at": "2026-12-27T10:15:00Z" },
      { "id": "uuid", "slot": 0, "change": "inserted", "at": "2026-12-27T10:42:10Z", "carrier": "Play", "iccid": "8948069876543210987" }
    ]
  }
}
```

`sim` is left out by an older build and by a device without a SIM slot (a Wi-Fi tablet).

`slots`: one entry per slot the phone can tell about at that moment, `slot` counted from 0. A slot
that is still being read (the phone is starting, a card was just put in) is left out of that
check-in; the server keeps what it knew of it.

| state | meaning |
|---|---|
| `present` | a card is in the slot and usable |
| `absent` | the slot is empty |
| `locked` | a card is in the slot but cannot be used: PIN or PUK asked, network lock, a disabled or unreadable card |

`carrier` (max 100 characters) is the operator's name as the card gives it; `iccid` (max 32
characters) is the card's own number. Both are left out for an empty slot. Android gives `iccid` to
the device owner only, and `carrier` on a phone that is not device owner only when it has one slot.
An eSIM profile shows up like a card in its slot.

### 15.2 Events

`events` holds the changes no check-in has delivered yet, oldest first, at most 50 (a phone that
stays offline longer keeps the newest). `id` is made on the phone; the same event is sent again
until a check-in was answered with `200`, so **the server keeps an `id` once** and ignores a repeat.

| change | when |
|---|---|
| `removed` | the slot had a card and is now empty |
| `inserted` | the slot was empty and now has a card; `carrier` / `iccid` are the new card's |
| `changed` | the slot has a card with another `iccid` and the phone never saw it empty (the card was swapped while the phone was off) |

`changed` needs the `iccid` of both cards, so only a device owner reports it. `present` ↔ `locked`
is not an event. The first look after enrolment is where the watch starts: it makes no event,
whatever is in the slots. Retiring or enrolling again forgets the slots and the unsent events.

`at` is when the app noticed the change (UTC). While the app's process gets the system's broadcast
(§15.3) that is a few seconds after the change; a change made while the phone was off is noticed
when the app next starts.

### 15.3 How the app notices

- A manifest receiver for `android.telephony.action.SIM_CARD_STATE_CHANGED`,
  `android.intent.action.SIM_STATE_CHANGED` and `android.telephony.action.CARRIER_CONFIG_CHANGED`
  looks at the slots 3 seconds after the broadcast (`TelephonyManager.getSimState(slot)`, no
  permission needed) and compares them with what it saw last.
- The same comparison runs at app start and before every check-in, so a broadcast that was missed
  still ends in an event.
- A new event asks for a check-in at once; it runs as soon as there is a network.
- Card details come from `SubscriptionManager.getActiveSubscriptionInfoList()` with the
  `READ_PHONE_STATE` permission the device owner already gives itself (§3.1).
- The app does nothing else on the phone: no alarm, no lock, no message to the driver. That is the
  owner's decision to make.

### 15.4 Backend work (not started)

- Store the last `sim.slots` per device and show them on the device page (state, operator, card
  number).
- Store `sim.events` per device, unique by `id` (a new table; a production migration needs the
  owner's approval). Show them in the device's history.
- Mark a device whose physical slot is `absent`, or whose last event is `removed` / `changed`, in
  the device list ("SIM removed", "SIM changed"). Whether the office is also told by e-mail or
  push is open.
- A "silent" mark for a phone that did not check in for longer than a limit the office sets
  (suggestion: 2 hours while its account is signed in). Without it a card that is taken out and
  left out is invisible until the phone is online again.
- Expected card per device (the office's own SIM list) is not part of this proposal.
- No new endpoint, no new policy field, no new command.

### 15.5 Not verified on a device

Nothing here was seen on a phone:

- that the three broadcasts reach the manifest receiver while the app is not running (Samsung,
  Hammer);
- that a starting phone never shows `absent` for a slot that has a card (it would make a false
  `removed` followed by `inserted`);
- that a device owner really gets `iccid`, and how an eSIM and a dual-SIM phone number their slots;
- the Webfleet tablets (built-in SIM, no slot the driver can reach).

## 16. Developer mode block (proposed 2026-12-27; the app side is built in 0.16.0, the backend is not)

Owner decision (2026-12-27): drivers must not get into developer mode on managed phones and
tablets. Blocked by default; the test phone is the exception.

### 16.1 New policy field (check-in response, `policy`)

```json
{ "blockDebugging": true }
```

Missing (an older server) = false. Device action: `DISALLOW_DEBUGGING_FEATURES`, set with the
restrictions of §3.5 at every check-in and counted for `policyVersionApplied` like them; lifted on
retirement with the others. Device owner only. Android then refuses to open "Developer options" and
switches USB debugging off, so nothing can be installed or changed over a cable and no mock
location app can be chosen.

### 16.2 What it also stops for the office

- No `adb` to that device while the block is on: no log reading, no install over a cable. The
  app's own update does not need it (§5.1).
- `WRITE_SECURE_SETTINGS` for remote help (§4.2) is given over `adb`. A device that already holds
  it keeps it; a device that does not must have the block lifted on the panel first, and put back
  afterwards.
- After the block is lifted the phone leaves USB debugging off: somebody switches it on again in
  the phone's settings.

### 16.3 Backend work (not started)

- `ManagedDevice.BlockDebugging` (boolean, default true). `policy.blockDebugging` carries it; a
  change raises `policy.version`. A production migration needs the owner's approval.
- A checkbox "Block developer mode (USB debugging)" among the restrictions on the device page.
- The devices already enrolled get `true` with the migration, **except the test phone** (Hammer
  Iron 6 5G, serial `20250507794`), which development reaches over a cable: the migration, or the
  office before the release, must leave it `false` there. If it does get the block, clearing the
  checkbox and one check-in lift it (then §16.2, last point).
- No new endpoint, no new check-in request field.

### 16.4 Not verified on a device

Nothing here was seen on a phone or tablet: that an open adb connection is closed when the
restriction arrives, and how Samsung, Hammer and the Webfleet PRO X show the blocked setting.

## 17. Hotspot within the data allowance (2026-12-27; app 0.18.0; backend built in DynamicONE PR #1184, not merged and not live)

Owner decision (2026-12-27): drivers may use the hotspot, as long as the SIM's monthly allowance is
not exceeded. The SIM cards have 100 GB a month in Germany and 50 GB a month in EU roaming. This
replaces the "blocked unless the office allows it" rule of §14 as the normal state; the switch of
§14 stays, for a device that must not share its internet at all.

### 17.1 New policy fields (check-in response, `policy`)

```json
{ "blockTethering": false, "tetheringDataLimitMb": 102400, "tetheringRoamingDataLimitMb": 51200,
  "dataPeriodStart": "2026-12-07T00:00:00+01:00" }
```

The two allowances are separate (owner, 2026-12-27: the 50 GB abroad come on top of the 100 GB),
so each is measured by itself and counts only where it is used:

- `tetheringDataLimitMb` (integer or null): the hotspot is off **while the phone is on its home
  network** once the mobile data used at home since `dataPeriodStart` (the usage of §6.2 without
  the part used abroad; the phone's own apps and the hotspot together) reached this many
  megabytes. Null or missing = no such limit.
- `tetheringRoamingDataLimitMb` (integer or null): the hotspot is off **while the phone is on a
  foreign network** once the mobile data used abroad since `dataPeriodStart` reached this many
  megabytes. Null or missing = no such limit.
- A phone that used up one allowance gets its hotspot back across the border, as long as the
  other one has room. A device that cannot tell whether it roams counts as at home, and a usage
  abroad the phone cannot read counts as used at home.
- Both need `dataPeriodStart`; without it nothing can be measured and nothing is blocked.

Device action: the same `DISALLOW_CONFIG_TETHERING` as §14, in force when `blockTethering` is true
**or** a limit is reached. Android switches a running hotspot off. Evaluated at every check-in,
whatever the policy's version, like the quota of §6.2; a new period lifts it at the first check-in
after `dataPeriodStart` moved. A counter the phone cannot read never blocks. Device owner only.

The driver gets one notification when a hotspot the office allows goes off ("this month's internet
allowance is used up" / "the allowance for abroad is used up"), in the app's language.

Only the hotspot is switched off. The phone's own apps keep their mobile data; taking that away
too is `mobileDataLimitMb` of §6.2, which is a separate decision.

### 17.2 New check-in request fields

```json
{ "mobileDataPeriodMb": 61234, "mobileDataRoamingPeriodMb": 12345, "tetheringQuotaBlock": "roaming" }
```

- `mobileDataRoamingPeriodMb` (integer or null): the part of `mobileDataPeriodMb` used on foreign
  networks; null when the phone cannot tell or holds no period start.
- `mobileDataPeriodMb` stays the whole usage; the usage at home is the difference of the two.
- `tetheringQuotaBlock` (`home`, `roaming` or null): which limit kept the hotspot off after the
  last check-in; null (left out) when none did. Like the other §6.5 fields it describes the state
  the last answer left, so it is one check-in behind.

### 17.3 How the phone measures

- Whole usage: `NetworkStatsManager.querySummaryForDevice(TYPE_MOBILE, …)` as in §6.2.
- Abroad: `NetworkStatsManager.querySummary(TYPE_MOBILE, …)`, the entries Android marks as
  roaming, added up. The hotspot's traffic is in both figures.
- Abroad now: `TelephonyManager.isNetworkRoaming` of the SIM that carries the data.
- It is the phone's own counter, not the operator's: all SIM slots together, nothing a card used
  in another device, and the operator may round differently.
- Precision is the check-in interval (15 minutes). A laptop on the hotspot can use several
  gigabytes in that time, so a limit a little below the allowance (for example 95 and 45 GB)
  keeps the real usage under it.

### 17.4 Backend (DynamicONE PR #1184: built and tested, not merged, not live)

What the backend does once that PR is live (its own description: backend `docs/91`, "Hotspot within
the data allowance"):

- **Office-wide values.** The device list has a card "Hotspot data allowance" with the two values
  in megabytes, at home and abroad; empty = no limit. The migration puts in 102400 and 51200 (the
  owner's 100 GB / 50 GB). Every phone and tablet gets them as `tetheringDataLimitMb` /
  `tetheringRoamingDataLimitMb`; a wall screen or PC gets none.
- **Per device.** Under "Block the hotspot" on the device page the office can type the device's
  own two values; each replaces the office-wide one for that device, empty = the office-wide one.
- **Policy version.** A change of the office-wide values raises `policy.version` of every device
  it changes something for and wakes it; a device with its own value is passed over. A change of
  a device's own value raises that device's version.
- **`dataPeriodStart`** is in every check-in answer, whatever `mobileDataLimitMb` is.
- **The data month starts on the 7th** (owner, 2026-12-27), not on the 1st of §6.2: the same card
  has the office-wide "day of the month the data month starts" (1–28; the migration sets 7).
  `dataPeriodStart` is the last such day at 00:00 office time (on the 3rd of January that is the
  7th of December). The same period counts for `mobileDataLimitMb`; the app needs no change, it
  measures from whatever `dataPeriodStart` says. A change of the day raises `policy.version` of
  every device and wakes it.
- **Version gate.** `blockTethering` is false only when the device's box is unticked **and** the
  app reports versionCode 40 or higher. An older app (and one that reports no version) keeps
  getting `true`, also on a device the office allowed under §14: its hotspot is blocked again
  until its app is updated.
- **Report.** `mobileDataRoamingPeriodMb` is stored with the period's `mobileDataPeriodMb` (left
  out = unknown, the old figure is not kept) and `tetheringQuotaBlock` at every check-in (left
  out = none). A `tetheringQuotaBlock` the server does not know is stored as none and never fails
  the check-in; a negative `mobileDataRoamingPeriodMb` is a 400.
- **Pages.** The device page and the driver phone page show the usage abroad next to the month's
  usage and a "Hotspot" row: blocked, allowed but waiting for the app update, or "Allowed · at
  home: 48.9 GB of 100.0 GB · abroad: 12.3 GB of 50.0 GB", with "Hotspot off: the allowance at
  home / for abroad is used up" in red. The usage at home is the month's usage without the part
  abroad. The device list shows the usage abroad and the same red mark in its data column.
- **`BlockTethering`.** The migration changes no device. A phone enrolled from now on starts with
  the box unticked; a tablet keeps it ticked. For the phones already enrolled the hotspot card has
  the button "Allow the hotspot on the phones that still block it" (all phones at once; tablets
  and any single device keep their own box).

Waiting for the owner's explicit yes, each on its own:

- the production migration `20261227121126_ManagedDeviceHotspotAllowance` (additive: four columns
  on `ManagedDevices`, the one-row table `ManagedDeviceSettings` with its first row), together
  with merging the PR (a merge to `main` starts a production release);
- lifting the hotspot block on the phones in use (the button above), and publishing app 0.18.0
  to the devices. Until a phone runs 0.18.0 its hotspot stays blocked whatever the box says.

### 17.5 Open, and not verified on a device

- Nothing here was seen on a phone: that a device owner may read the per-app summary, that
  Samsung and Hammer count the hotspot's traffic there (hardware offload), and that the hotspot
  comes back by itself after the limit is lifted (the driver switches it on again).

## 18. Android 6 devices and devices without push (2026-12-27, app 0.19.0; no backend change)

The TomTom PRO 8275 vehicle tablets run Android 6.0.1 and have no Google Play services. From 0.19.0
the app installs on Android 6 (sdk 23) and enrols there like a Webfleet PRO 8475: without device
owner, so "Limited" control.

### 18.1 What such a device answers

- `reboot` on a device owner whose Android is older than 7: `unsupported` / `android_too_old`
  (new `detail`; the status is the known one).
- `accessibilityEnabled` is always `false` before Android 7: the system cannot perform touches for
  the app, so a remote session is view only. The app does not offer to switch the service on.
- The trailer tag scan (§9) does not start before Android 8; the device reports no tags.
- The SIM report (§15) leaves out the slots (their state cannot be read per slot before Android 8).
- `mobileDataRoamingPeriodMb` (§17) is not measured before Android 7 (the system does not tell the
  usage abroad apart).
- The wallpaper (§6) is set for the home screen; Android 6 has no separate lock screen wallpaper.

### 18.2 A device no push can reach

Without Google Play services no `device.command` push arrives (§3.6) and the check-in carries no
`pushToken`. Such a device asks instead: while the app's process lives it sends a check-in every
60 seconds and runs the commands of the answer like after a push (an `app.update` is left to the
worker, §5.1). With the process gone the periodic check-in of §3.2 goes on. For the office this
means: a command reaches the tablet within about a minute while the app runs, within the check-in
interval otherwise. The server may see up to 60 check-ins an hour from such a device.

The 60 seconds are fixed in the app; `checkInSeconds` (§3.2) keeps its meaning for the periodic
check-in.

### 18.3 Open

- A wake-up call (docs/25) and a road photo request (docs/24) are read by the id their push
  carries; there is no way to ask for the open ones, so they do not reach a device without push.
  Proposed, not built: deliver both as commands in the check-in answer, or add an endpoint that
  lists the open ones.
- Such a device cannot update itself (no device owner): a new version is installed by hand.

## 19. Connection report (2026-12-28; app 0.22.0; backend live since 2026-12-28, DynamicONE PR #1192)

Owner request (2026-12-28): drivers say "the internet does not work" and the app gets the blame. The
office must be able to see, at the moment it is asked, whether a device's internet works, and
afterwards when it did not and why.

Two things answer that, both in the check-in, from every enrolled device (device owner or not):

- **Now**: the state of the connection at the moment of the check-in. The office presses "check
  now", which is the known `sync` command (§3.4): the push wakes the device, the check-in that
  follows carries the fresh state within seconds. **A device that does not answer has no internet
  at that moment, or is off**: no command can reach it, so no answer is the finding.
- **Before**: the times the device had no internet, written down on the device and sent with the
  next check-in that gets through. They tell a phone without a network apart from a server that
  did not answer.

No new endpoint, no new command, no new policy field. `networkType` (§3.2) stays as it is.

### 19.1 New check-in request field

```json
{
  "connection": {
    "transport": "wifi | cellular | other | none",
    "validated": true,
    "airplaneMode": false,
    "cellular": { "operator": "Telekom.de", "generation": "2g | 3g | 4g | 5g", "signalLevel": 3, "roaming": false, "dataEnabled": true, "dataRoamingEnabled": true },
    "roundTripMs": 412,
    "outages": [
      { "id": "uuid", "from": "2026-12-28T10:15:00Z", "to": "2026-12-28T10:42:10Z", "cause": "no_signal" }
    ]
  }
}
```

`connection` is left out by an older build.

- `transport`: what carries the device's traffic now. `other` is a cable or a VPN. `none` cannot
  be seen in a check-in that arrived over the device's own network, but stays in the list.
- `validated`: Android's own test says this network reaches the internet. `false` with a transport
  is a network without internet (a Wi-Fi that asks for a login, an operator that stopped the data).
- `airplaneMode`: flight mode is on (the check-in then came over Wi-Fi).
- `cellular`: the SIM that carries the mobile data; left out on a device without a SIM slot. Every
  field may be missing when the device cannot tell:
  - `operator` (max 100 characters): the network the phone is registered on, which abroad is the
    foreign operator;
  - `generation`: needs the phone permission, so in practice only a device owner sends it;
  - `signalLevel`: 0 (none) to 4, Android 9 and later;
  - `roaming`: the phone is on a foreign network;
  - `dataEnabled`: the "mobile data" switch of the phone, Android 8 and later;
  - `dataRoamingEnabled`: the "data roaming" switch of the phone (§20).
- `roundTripMs`: how long the device's previous check-in took, request to answer, in
  milliseconds; null in the first check-in of a process. After a `sync` the device checks in twice
  (once for the command, once after its result, §3.2), so the second one carries the time of the
  first: a measurement a few seconds old.
- `outages`: see §19.2.

### 19.2 Outages

An outage is a time without working internet that has ended. `outages` holds the ones no check-in
has delivered yet, oldest first, at most 50 (the newest are kept). `id` is made on the device; an
outage is sent again until a check-in was answered with `200`, so **the server keeps an `id`
once** and ignores a repeat. `from` and `to` are UTC, by the device's clock.

| cause | meaning at the start of the outage |
|---|---|
| `airplane_mode` | flight mode was on |
| `no_sim` | no usable SIM card (see also §15) |
| `mobile_data_off` | the phone's "mobile data" switch was off |
| `data_roaming_off` | the phone was on a foreign network and its "data roaming" switch was off (§20) |
| `no_signal` | the SIM had no reception (signal level 0) |
| `no_network` | no network although none of the above was seen (a Wi-Fi tablet out of range, a phone whose operator gave no data connection) |
| `no_internet` | a network was connected, but Android found no internet behind it |
| `server_unreachable` | **the device's internet worked (Android's test passed) and the check-in still failed**: no connection to DynamicONE, or an answer 5xx. `from` is the failed check-in, `to` the next check-in that worked |

Rules:

- The cause is read 3 seconds after the connection was lost and is not changed afterwards.
- An outage of the device's network shorter than 30 seconds is dropped (a change of cell, Wi-Fi to
  mobile data). A `server_unreachable` outage is always kept.
- One outage is open at a time. A `server_unreachable` outage ends when the device loses its
  network; the network outage follows it.
- The watch runs while the app's process lives (a callback on the default network, Android 7 and
  later; an Android 6 device reports only `server_unreachable`). An outage that begins **and** ends
  while the process is gone is not seen. One that is open when the process ends is closed by the
  first look afterwards, so its `to` can be late.
- `server_unreachable` is noticed only by a check-in, so its times are as coarse as the check-in
  interval.
- Retiring or enrolling again forgets the outages.

### 19.3 Backend (DynamicONE branch `feature/device-connection-report`, `docs/91_DeviceManagement.md` "Connection report")

Live in production since 2026-12-28 (DynamicONE PR #1192, migration
`20261228190229_ManagedDeviceConnection` applied). The page was not opened in a browser yet.

- The last `connection` is kept per device and shown on the device page of a phone or tablet in
  the card "Internet connection": state at the last check-in, transport, operator, generation,
  signal, roaming, both switches (mobile data, data roaming), flight mode, round trip.
- "Check connection now" on that card sends `sync` and reloads the page every 3 seconds. **Any
  check-in after the button is the answer**, so it works with every app version. No check-in
  within 45 seconds (90 for a device without a push token, §18.2) is shown as "the device did not
  answer: no internet at the moment, or switched off", with the last check-in.
- `outages` are kept per device, unique by `id` (table `ManagedDeviceOutages`), and the card lists
  the last 30 with from, to, duration and cause; `server_unreachable` is red.
- What the server accepts: `roundTripMs` 0…600000 and `signalLevel` 0…4 (else dropped); `transport`,
  `generation` and `cause` as lower case letters, digits and `_`, at most 30 characters, unknown
  words kept as given; an outage whose `to` is before its `from` is left out, one that ends in the
  future gets the server's time. Nothing in `connection` fails a check-in.
- Not built: a mark in the device list, a message to the office, a clean-up of old outages.

### 19.4 Not verified on a device

- that the default-network callback keeps arriving while the app is in the background (Samsung,
  Hammer, the Webfleet tablets);
- which fields a phone that is not device owner really gives (`generation`, `dataEnabled`);
- the cause right after flight mode or the data switch (whether 3 seconds are enough);
- how often short outages happen on the road, i.e. whether 30 seconds is the right limit.

## 20. Data roaming stays on (owner's decision 2026-12-28; reworked in app 0.22.2; no backend change)

The trucks drive abroad: a phone whose "data roaming" switch is off has no internet behind the
border, and Android ships with the switch off. Owner's decision: it is on, on every phone.

**What 0.22.0 did does not work.** It wrote `Settings.Global.DATA_ROAMING` through
`DevicePolicyManager.setGlobalSetting`, the one roaming setting a device owner may write. Since
Android 10 the phone keeps a switch per SIM and no longer reads that setting. Seen on 29 December
2026: Dyna31 (Hammer Iron V, Android 14, device owner, 0.22.1) reported the switch off, and on the
test phone (Hammer Iron 6, Android 16) the switch stayed off with the setting at 1. Android has no
call for the per-SIM switch that a device owner may use.

**Since 0.22.2 the app taps the switch itself** (owner's decision 2026-12-29), through the
accessibility service of remote help (§4.2, on every managed phone since §4.3):

- When: the policy does not block roaming, the SIM that carries the data reports its switch off
  (`TelephonyManager.isDataRoamingEnabled`), the service runs, the screen is on and unlocked and
  nobody is on the phone (Android greys the page out during a call). Asked at every check-in and
  each time the screen goes on or is unlocked.
- How: the app opens the phone's own page (`Settings.ACTION_DATA_ROAMING_SETTINGS`, with the data
  SIM's subscription id), finds the row by the title the settings app itself carries in the phone's
  language (its string resource `roaming`, then a short list of usual titles), taps its switch,
  answers the "Allow data roaming?" question with the dialog's positive button
  (`android:id/button1`) and goes back. The driver sees the page for about two seconds and is back
  where they were. The service declares `flagReportViewIds` for that button.
- A page the app cannot operate (another layout, a greyed-out switch, a tap the phone ignores) is
  left again and not opened for six hours, so a phone the app cannot handle is not shown its
  settings at every check-in. The office reads the real switch as
  `connection.cellular.dataRoamingEnabled` (§19.1), and an outage abroad with the switch off as
  `data_roaming_off` (§19.2).
- Not when `blockDataRoaming` (§6.1) is true: then Android itself keeps the switch off. The server's
  default is false; a device whose box is ticked on its device page stays without roaming.
- Device owner only, like the rest of the policy; a phone whose remote help is off is not switched.
- The old setting is still written: it is the switch itself before Android 10.
- The **mobile data** switch: not touched until 0.22.3, switched on too since 0.22.4 (below).

**Since 0.22.4 the app switches mobile data on as well** (owner's decision 2026-12-29). A freshly
reset Hammer Iron V starts with mobile data off: the phone-wide default of that ROM is off and no
value is stored for the SIM yet. On Dyna01 this looked as if the app had switched it off when
remote help was allowed; the phone's own record and two replays showed that the app only touched
the roaming row.

- Same page, same visit: the "Mobile data" row first (string resources
  `mobile_data_settings_title`, `data_usage_enable_mobile`, `mobile_data`, then usual titles), then
  the roaming row.
- When: the device is device owner with a policy applied, the phone has a SIM card and reports its
  mobile data switch off. From Android 12 the report is the switch itself
  (`isDataEnabledForReason(DATA_ENABLED_REASON_USER)`), which is also what
  `connection.cellular.dataEnabled` (§19.1) now carries; older phones keep `isDataEnabled`.
- The office has no setting for it: a vehicle phone without mobile data is out of reach on the
  road. `restrictMobileData` (§6) is another thing, it holds single apps off mobile data.
- A switch that shows on while the phone reports off is never tapped (a tap would switch it off);
  that counts as a failure and the page is not opened again for six hours.
- Leaving the page: the app steps back only while its own page or question is in front, three
  steps at most. Until 0.22.3 it stepped back three times while any settings page was in front,
  which threw a driver who was in the phone's settings out to the home screen. A settings page
  that was in front before and is not the app's page is not left at all.

Seen on Dyna01 (Hammer Iron V, Android 14, SIM in slot 2, phone in Turkish, MediaTek's own page
`com.mediatek.settings.network.MobileNetworkSettings`) on 29 December 2026 with 0.22.4 over a
cable, both switches off each time: from the home screen, from the accessibility settings page and
with the mobile network page left open in the background, both switches were on within about three
seconds and the screen the driver was on was back in front
(`data_roaming_switch {on=true, switches=mobile_data,data_roaming}`).

Seen on the test phone (Hammer Iron 6, Android 16, one SIM, phone in English, app in Turkish) on
29 December 2026 with 0.22.2: roaming switched off in the settings, home screen in front; when the
service started, the app opened the page, the switch was on again and the home screen back in front
within about two seconds (`data_roaming_switch {on=true}` in the log). Not seen on a device: the
start at a check-in and after an unlock on their own, a phone with two SIMs, Samsung phones.
Dyna24 (Xiaomi 24040RN64Y) still reported its roaming switch off on 29 December 2026 with 0.22.3:
the app cannot operate that phone's page (not looked into).

## 21. Camera view: a camera's picture on the office's screen, read out, and the office's voice (2026-12-30, app 0.23.0)

The owner's wish (30 December 2026): a phone carries an external camera; the office must see that camera
live on a page of DynamicONE, have the writing in the picture read by AI as it appears, and speak into the
headset connected to the phone.

### 21.1 Where the picture comes from

The camera of the first set-up (Galaxy A13, Android 14) is a Wi-Fi mini camera: it opens its own Wi-Fi
network, the phone joins it, and the maker's app (LookCam, `com.view.ppcs`) shows the picture. Android does
not list it as a camera (no entry in Camera2, no USB device), so no other app can open it. The one way to
its picture is the phone's screen while the maker's app shows it.

So the camera view **is a remote session** (§4): the same request, the same consent on the phone, the same
stream. The office's page only shows it differently (backend `docs/DeviceCameraView.md`): the picture large,
the part of the screen that holds the camera cut out, a panel with the text read from it, and a microphone
button. Nothing new is needed on the phone for the picture and the reading.

While the phone is on the camera's Wi-Fi it has no internet there: the stream travels over mobile data
(§21.4). The phone needs a SIM with data.

### 21.2 The office's voice

Server → device, new in 0.23.0:

- text `{"t":"voice","on":true}` when the office starts speaking and `{"t":"voice","on":false}` when it stops;
- binary: the sound, raw PCM, 16 bit little endian, mono, 16 000 Hz, about a tenth of a second (3 200 bytes)
  per message and never more than 16 000 bytes. Binary messages outside `on` are ignored.

The app plays it as media (`AudioTrack`, usage media, content speech): through a connected headset, wired or
Bluetooth, otherwise the loudspeaker, at the phone's media volume. Sound that does not fit the player's
three-quarter-second buffer is dropped, so the voice never runs late. Nothing is stored. The phone's own
microphone is **not** used: sound travels one way, office → phone.

The app says it can do this with `"voice":true` in `hello` (§4.1); the server sends voice only to such a
device and the page shows its microphone button only then.

### 21.3 Limits and open points

- Consent stays as in §4: somebody at the phone accepts the request and Android's own screen capture
  question, once per session. A session ends after 30 minutes (server limit). A camera that must stream
  unattended or all day needs another design; not built.
- The phone must be enrolled (§3.1). It does not have to be a device owner.
- Not verified: the whole chain on the A13 with the camera; latency of the voice over mobile data.

### 21.4 Online beside a Wi-Fi without internet (0.23.1)

Measured on the A13 on 30 December 2026: once the phone's user tells Android to keep the camera's Wi-Fi
although it has no internet, that Wi-Fi is Android's default network. Mobile data is not even brought up
(only the operator's telephony network is), nothing reaches the server and no push arrives. The device page
showed the phone online only because it had been on another Wi-Fi a moment before.

Since 0.23.1 the app helps itself (`core/network/CellularFallback.kt`), from Android 8 on:

- While the default network is a Wi-Fi that Android has not validated for six seconds, the app asks Android
  for a mobile data network (`requestNetwork`, transport cellular, capability internet; permission
  `CHANGE_NETWORK_STATE`) and sends this process's connections over it (`bindProcessToNetwork`). Only this
  app: the camera's app stays on the Wi-Fi and keeps its picture.
- It gives mobile data back the moment the default network has internet again or is no Wi-Fi.
- Google's push service is another process and stays offline there. So while the app is online this way it
  asks for the office's commands with a quick check-in every 20 seconds (the polling of §18.2, which a
  device without push does every 60 seconds), and once a minute for the rest a push would bring. A remote
  session request (90 seconds to answer) is therefore seen within 20 seconds. This runs while the app's
  process lives; the remote help service (§4.3) keeps it alive on an enrolled phone.
- Mobile data must be switched on and the SIM must have data (abroad: roaming, §20). The periodic check-in
  of §3.2 is a WorkManager job that waits for a validated network and does not run there.

No backend change. The server sees up to 180 check-ins an hour from such a phone.

## 22. Wake-up alarm switch (owner's decision 2026-12-31, app 0.26.0; backend not built)

Owner decision (2026-12-31): the office must be able to switch the driver's wake-up alarm at the end of the
daily rest (docs/16 §1) off and on from DynamicONE, per phone and per tablet, and it is **off unless the
office switched it on**.

### 22.1 New policy field (check-in response, `policy`)

```json
{ "restAlarm": true }
```

Missing or false (an older server included) = no wake-up alarm on this device. The app keeps the last value
it was given and follows it:

- false: no alarm is set, an alarm already set is cancelled, a ringing one stops, and an alarm Android still
  fires does not ring. The alarm line on the tachograph card and the "Wake-up alarm" entry in the profile
  are not shown. The tachograph card itself stays.
- true: the alarm works as in docs/16 §1, with the driver's own choices (sound or notification, lead time,
  off for one rest).

It does not need a device owner: every enrolled device follows it, the tablets with limited control
included. A device that is not enrolled, or was retired, has no alarm. It is not a restriction and is not
counted for `policyVersionApplied`. The value is per device, not per driver: a driver with a phone and a
tablet is woken only by the devices the office chose.

### 22.2 Backend work (not built)

- `ManagedDevice.RestAlarm` (boolean, default false, the devices already enrolled included).
  `policy.restAlarm` carries it; a change raises `policy.version` and asks the device to check in the way
  the other policy changes do.
- A checkbox "Wake-up alarm at the end of the daily rest" on the device page, and in the bulk edit if the
  device list has one.
- No new endpoint, no new check-in request field.

### 22.3 What changes when 0.26.0 reaches the devices

Until now the alarm rang on every device whose build has the daily shift (`app.driverShift=true`). From
0.26.0 on it rings nowhere until the backend sends `restAlarm: true` for a device. A switch made in the
office is in force after the device's next check-in (at the latest 15 minutes, §3.2).

### 22.4 Not verified on a device

Nothing here was seen on a phone or tablet.

## 23. Printing a PDF on the A4 printer beside the device (owner's request 2027-01-02, app 0.28.0; backend not built)

Owner's request (2027-01-02): a Fichero A4 thermal printer is connected to a vehicle's tablet over Bluetooth.
The office chooses a PDF on the device's page in DynamicONE and the tablet prints it. The driver does
nothing on the tablet.

It does not need a device owner: every enrolled device prints, as long as the app may use Bluetooth (§23.4).

### 23.1 Command `print.document`

Payload:

```json
{
  "documentId": "7c1d2e3f-4a5b-4c6d-8e7f-9a0b1c2d3e4f",
  "sizeBytes": 184320,
  "sha256": "64 hex digits",
  "copies": 1,
  "fileName": "CMR 4711.pdf"
}
```

- `sizeBytes`: 1 to 20 971 520 (20 MB).
- `copies`: optional, 1 to 5, default 1. Copies come out one whole document after the other.
- `fileName` is for people; the device does not read it.

Device action, in this order:

1. A missing or malformed field (`documentId` not a uuid, `sizeBytes` out of range, `sha256` not 64 hex
   digits, `copies` not a whole number from 1 to 5) → `failed` / `invalid_payload`.
2. Less free space than `sizeBytes` plus 50 MB → `failed` / `no_space`.
3. `GET mdm/print-documents/{documentId}/download` (§23.2) into the app's cache → on any failure `failed` /
   `download_failed`.
4. The file is not `sizeBytes` long or its SHA-256 is not `sha256` → `failed` / `checksum_mismatch`.
5. The file is opened as a PDF. Not a PDF the device can draw (damaged, password protected) → `failed` /
   `not_a_pdf`. Pages times `copies` more than 30 → `failed` / `too_many_pages`.
6. The printer is looked for and greeted (§23.4), then every page is drawn, sent and fed out, one after the
   other. The results are in §23.3.

The downloaded file is deleted when the command ends, whatever its outcome. It is never shown to the driver
and never kept.

Like `app.install`, the command does not run inside the check-in a push started (§3.6): the push asks for the
worker's check-in, which runs it. A print is never started twice: a process or a check-in that ended while the
command ran answers `failed` / `interrupted` at the next check-in, because paper may already be out. The
office sends a new command to print again.

### 23.2 `GET mdm/print-documents/{documentId}/download` (device credential)

The PDF as `application/pdf`, read as a stream. `404 print_document_not_found` when the document is not for
this device or is gone. The server may delete the file once the command has a result or has expired.

### 23.3 Command `print.test` and the results of both commands

`print.test` has no payload: the device prints one test page (§23.5). It is the way to see from the office
that a printer is there and works.

| status | detail | meaning |
|---|---|---|
| `succeeded` | `printed:{sheets}` | the printer took every page; `sheets` = pages × copies |
| `unsupported` | `no_bluetooth` | the device has no Bluetooth Low Energy |
| `failed` | `bluetooth_off` | Bluetooth is switched off on the device |
| `failed` | `bluetooth_permission` | the app may not use Bluetooth and cannot give itself the permission (§23.4) |
| `failed` | `printer_not_found` | no such printer is paired, connected or heard nearby |
| `failed` | `printer_connect_failed` | the printer was found but no connection came up (switched off, out of reach) |
| `failed` | `printer_unknown` | something with the printer's name answers, but not as the model does |
| `failed` | `printer_no_answer` | the printer did not confirm a page within 2 minutes |
| `failed` | `printer_error` | the printer answered with an error |
| `failed` | `printer_link_lost` | the connection broke while a page was sent |
| `failed` | `busy` | another print is running on the device |
| `failed` | `not_a_pdf`, `too_many_pages`, `interrupted` | see §23.1 |

A failure after the first sheet carries the number of sheets that are already out: `printer_no_answer:2`
means two sheets came out and the third was not confirmed. A failure before the first sheet has no number.

**`printed` is not "somebody holds the paper".** This printer does not tell whether it has paper or whether
its lid is closed (§23.4). It confirms that it took the page. The office page should say "sent to the
printer", not "printed", and the driver is the one who can tell the rest.

### 23.4 The printer: what the app knows and where it comes from

The printer is the Fichero A4 portable thermal printer (model name `FICHERO_6181`, sold by Action). It is
not a receipt printer: it does not speak ESC/POS, and no Android print service knows it. Its maker publishes
no description of its language. What the app sends is what third parties read out of the maker's own app and
tried on the printer (`gueritta/fichero-protocol-re`, `PROTOCOL-6181.md`, read 2027-01-02). That repository
has no licence: nothing was copied from it, the app's code is its own, written from the described facts.

- **Finding it.** A Bluetooth Low Energy device whose name starts with `FICHERO_6181` (it advertises
  `FICHERO_6181_BLE`): first among the devices paired in the system's settings, then among those something
  is connected to, then by listening for 15 seconds. Listening needs Android's location permission, which the
  app never takes for printing: it works on a device the office already lets listen for trailer tags (§9),
  on any other device the printer has to be paired in the settings once.
- **Permission.** Android 12 and newer: `BLUETOOTH_CONNECT`. A device owner grants it to itself. A device
  with limited control cannot: there the printer trial (§23.5) asks for it on the screen once, or the command
  answers `bluetooth_permission`.
- **Talking to it.** Service `FF00`; writes to `FF02` in packets of 20 bytes; the printer's answers come as
  notifications on `FF01` and `FF03`.
- **Greeting.** `10 FF 20 F0` asks for the model. Only a device that answers with `FICHERO_6181` within
  5 seconds gets a page (`printer_unknown` otherwise).
- **A page.** `10 FF 10 03 01` (continuous paper), twelve `00`, `10 FF FE 01` (enable), the picture,
  `1D 0C`, `1F 11 50`, `1B 4A 50` (feed 10 mm), `10 FF FE 45` (stop). Then the app waits up to 2 minutes for
  the printer's `AA`. A two-byte answer that starts with `FF` is an error.
- **The picture.** 1648 dots wide (the whole print head, 8 dots a millimetre, 206 mm), one bit a dot, as
  `1F 10` + width in bytes (2 bytes, high first) + rows (2 bytes, high first) + packed length (4 bytes, high
  first) + the rows packed with zlib. The app never builds a wider row: the source says a wider one locks the
  printer up until it is switched off and on.
- **Drawing.** A PDF page is drawn by Android's own renderer to the width of the print head; a landscape page
  is turned a quarter so it fills the paper. Grey and colour become a pattern of black dots.

What the printer cannot tell, by the same source: paper out, lid open, overheating (its status command stays
silent on this model). A stuck printer recovers only by switching it off and on.

### 23.5 The printer trial

`print.test` and the trial print the same page: a frame on the outermost dots, a filled top left corner, a
ruler in centimetres across and down, sixteen shades of grey, thin lines, letters of the app's languages.
It carries no sentence, so it is the same in every language.

The trial is an activity only a computer on the USB cable can start (it is protected by a permission the adb
shell holds and no app can get); it is in no menu:

```
adb shell am start -n com.dynamictransport.dynamicone/.core.print.PrinterTrialActivity
```

`--es framing plain` sends the page unpacked (`1D 76 30 00` + width and rows, low byte first). `--ez pdf true`
prints `print-trial.pdf` from the app's folder on the shared storage
(`/sdcard/Android/data/com.dynamictransport.dynamicone/files/`). The outcome is on the screen and in the log
under `PrinterTrial`.

### 23.6 Backend work (not built)

- Storage for the uploaded PDF (at most 20 MB, `application/pdf` only, checked by its first bytes), its
  SHA-256 and size; kept until the command has a result or expired, then deleted.
- On the device page: "Print a PDF" (file, copies 1–5) and "Print a test page". Each creates a command
  (`print.document` / `print.test`) and a push like every command. Shown only for a device whose DynamicONE
  is 0.28.0 (60) or newer: an older one answers `unsupported` / `unknown_type`.
- §23.2's download endpoint, with the device credential, for the device the command belongs to only.
- The device's history shows the result with the texts of §23.3. Suggested expiry of the command:
  15 minutes, so a document does not come out of the printer hours later in front of somebody else.
- Who may print: the same right as the other device commands, unless the owner decides otherwise.

### 23.7 Open, and not verified on a device

- **Nothing here has printed a page yet.** The bytes come from a third party's notes. The first trial on the
  tablet decides whether the packed picture or the plain one is used, whether a set bit is black, and whether
  the page is the right way round.
- Whether the printer paired in the tablet's settings is the Low Energy device the app needs is not known.
- Single sheets against a roll: only the setting for continuous paper was seen printing.
- Several pages over one connection were not seen in the source; the app sends each page as its own job.
- A page takes as long as its packed size: text is seconds, a full-page photo can be minutes.

## 24. Bluetooth stays on (owner's decision 2027-01-02, app 0.29.0; backend not built)

Owner decision (2027-01-02), after a trailer tag (§9) went unheard by the phone of the truck it was coupled to:
Bluetooth must be on by itself on the phones and the tablets, and the office must be able to switch it off and
on from DynamicONE.

### 24.1 New policy field (check-in response, `policy`)

```json
{ "bluetoothOn": true }
```

Missing, null or true (an older server included) = the app keeps Bluetooth on. False = the office switched it
off. The app keeps the last value it was given:

- true: Bluetooth is switched on at every check-in that finds it off, at process start, and at once when
  somebody switches it off (the app follows the system's Bluetooth state while its process lives; a process
  that is not running puts it right at the next check-in, at the latest 15 minutes later, §3.2). When it comes
  on, the trailer tag scan (§9.1) starts again at once.
- false: Bluetooth is switched off once, when the value arrives. After that the switch is the driver's: the
  app neither switches it off again nor on.

It is not a restriction and is not counted for `policyVersionApplied`. A device that is not enrolled, or was
retired, is left alone.

### 24.2 New check-in request field

```json
{ "bluetoothOn": true }
```

The state of the switch when the check-in is sent; left out on a device without Bluetooth. Sent by every
enrolled device. It is the state before the answer of the same check-in is applied: after the office switches
Bluetooth on, the device page shows it with the check-in after.

### 24.3 Which devices can do it

Android lets an ordinary app switch Bluetooth only up to Android 12; from Android 13 on only a device owner
may.

| Device | Switches Bluetooth |
|---|---|
| Device owner, any Android version | yes (it grants itself the "nearby devices" permission on Android 12+) |
| Limited control, Android 11 and older (PRO 8475, PRO 8275) | yes |
| Limited control, Android 12 | only when the "nearby devices" permission was given (the printer trial of §23 asks for it) |
| Limited control, Android 13+ (a PRO X without device owner) | no: the app only reports the state |

The driver is not kept out of the Bluetooth settings (no `DISALLOW_BLUETOOTH`, no `DISALLOW_CONFIG_BLUETOOTH`):
pairing the truck's hands-free set and the printer stays possible.

### 24.4 Backend work (not built)

- `ManagedDevice.BluetoothOn` (boolean, default true, the devices already enrolled included);
  `policy.bluetoothOn` carries it, and a change raises `policy.version` and asks the device to check in the
  way the other policy changes do.
- The check-in stores the reported `bluetoothOn` (nullable) and the device page shows it: on, off, or unknown.
- A checkbox "Keep Bluetooth on" on the device page of a phone and of a tablet, ticked by default.

### 24.5 Verified

2027-01-02 on the Hammer Test phone (Android 15, device owner) with this build: Bluetooth was off, the first
check-in switched it on; switched off from the shell, it was on again within three seconds. Not tried: a tablet
with limited control, and the office's off (the backend does not send the field yet).
