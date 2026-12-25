# 34 — Office-managed accounts on vehicle phones and tablets

Status: proposed 2026-12-17. App side implemented on `feature/office-managed-sessions` (not released).
Backend: §2–§9.3 built in dynamictransport/DynamicONE#1160, merged and live in production since
2026-12-18 (`ba26642`, migration `20261217180743_OfficeManagedAccounts` applied; backend doc
`docs/97_OfficeManagedAccounts.md`). Not yet tried with a real phone or in the office pages. The
lines marked "backend #1160" below are what that PR does, as its author reported it.

## 1. Purpose

Phones and tablets stay in the truck; drivers change. A driver who goes on leave and does not sign out
leaves his account, his pay and his documents open for the next driver. The office therefore manages the
account on each managed device (docs/29):

- the office sees which DynamicONE account is signed in on each device,
- a planner signs an account out or signs a driver in from the office, without the driver typing a password,
- the office keeps the phone number of each device and can send the driver his sign-in details,
- a vehicle tablet never shows personal data (pay, personnel documents, signatures, cash, leave).

Decisions taken by the owner (2026-12-17):

- Drivers do not use an authenticator. (Already true: the Driver and Mobile API ask for a second factor only
  when the account enabled one, and MFA management excludes driver-app-only accounts.)
- Planners manage driver accounts only, and only on devices used by drivers (`driver-phones.use`).
- Tablets show vehicle documents only.
- Passwords are not stored readable. The office sets a new password and sees it once (§6).
- Phones and tablets belong to vehicles: every managed device is paired with a vehicle (§9).

- A change of the vehicle's driver signs the new driver in on the vehicle's devices automatically (§9.3).

- The tachograph card only suggests a sign-in to the office, it triggers nothing (§9.4).

## 2. The device reports its account (check-in)

New fields of the `mdm/check-in` request (docs/29 §3.2). An app older than this contract sends none of
them; the server then keeps showing what it derives from the push registration, as today.

```json
{
  "accountSignedIn": true,
  "accountUserId": "uuid or null",
  "accountDisplayName": "Anna Nowak or null"
}
```

- `accountSignedIn` false: nobody is signed in; the other two are left out.
- `accountSignedIn` true with no `accountUserId`: an account is signed in but still has to change its
  password (`me` was not read yet).
- The server stores the three values and the time on the device record and shows them in Device management
  and Driver phones. They replace the join over `DriverDevice.InstallationId` for apps that send them.

A check-in follows every finished command (docs/29 §3.2), so the office sees the new state seconds after a
sign-in or sign-out command.

Since 0.13.2 a check-in also follows every change of the signed-in account on the phone itself (the driver
signs in or out, the session ends): the office does not show the previous account until the next periodic
check-in.

## 3. Commands

Both are sent like every other command (check-in response, `device.command` push). Neither needs device
owner. Planners may send both (add them to the limited command set of `DriverPhonesController`).

### 3.1 `account.signIn`

Payload:

```json
{ "userId": "uuid", "displayName": "Anna Nowak" }
```

The command lives for 15 minutes. No password and no token is ever put into a command.

Device action:

1. The account `userId` is already signed in → the phone asks the server whether that session still works
   (`GET me`). It works → `succeeded` / `already_signed_in`, nothing else happens. The server cannot be
   asked → `failed` / `offline`. The session ended on the server (the driver was signed in on another
   vehicle's devices, his password was reset) → the phone closes it, keeping what the driver has not sent
   yet, and goes on with step 2. Since 0.13.2; older apps answer `already_signed_in` without asking.
2. `POST mdm/account-session` (§3.2) with the command's id.
3. A refusal or a network error → the session on the phone stays as it was; `failed` / `offline` (no
   network, 5xx) or `failed` / `sign_in_failed` (anything else).
4. Another account is signed in → it is signed out as in §3.3.
5. The tokens are stored and `me` is read as after `auth/login`. `me` without a module → the tokens are
   dropped, `failed` / `no_app_access`.
6. `succeeded` / `signed_in`.

A command id runs once on the phone (docs/29 §3.2). A sign-in that failed is over: the office sends a new
command.

### 3.2 `POST mdm/account-session` (device credential)

```json
{ "commandId": "uuid" }
```

`200`: the body of `auth/login` (`tokenType`, `accessToken`, `expiresIn`, `refreshToken`,
`refreshTokenExpiresAtUtc`, `mustChangePassword`). `mustChangePassword` is always `false` here: nobody typed
a password, and the driver must not be stopped by a password screen on a phone the office signed in.

The server:

- accepts only a pending, unexpired `account.signIn` command of the calling device → otherwise
  `404 command_not_found` (backend #1160: also for a command that already has a result),
- hands the session out once → a second call answers `409 account_session_used`,
- refuses an account that is disabled or locked, or that is not a driver when a planner sent the command →
  `403 account_not_allowed` (backend #1160: also a closed account and a dashboard-only account),
- creates the session with `mobile: true` like `auth/login` of the Mobile API, bound to the device (§4),
- ends the account's sessions on **other managed vehicle devices of the same kind** (a driver uses one truck;
  his personal, unmanaged phone is not touched). Backend #1160: for a device paired with a vehicle the
  sessions end on the devices of **other vehicles**, so the phone and the tablet of one truck keep the same
  driver; "same kind" applies only to a device without a vehicle,
- writes an audit record: who sent the command, which account, which device.

The second factor is not asked: the device credential, held in the phone's Keystore and issued at enrolment
by the office, is the proof that this is a company device.

### 3.3 `account.signOut`

Payload: none. Device action: unregister the push registration, revoke the session (`auth/logout`), delete
the tokens and the account's cached data (trips, pay, documents, messages, photo). Result `succeeded` /
`signed_out`, or `succeeded` / `not_signed_in` when nobody was signed in.

What the driver did offline and the phone could not send yet is **kept**, as after an expired session
(CLAUDE.md §8): the same driver sends it after his next sign-in on this phone. It is dropped when another
account signs in, as today.

The server also revokes the device's session when it creates the command, so a phone that is switched off
cannot keep using the old session. Known limit: actions the phone had not sent before that are answered
`401` and wait for the driver's next sign-in. If that is not acceptable, the server must accept idempotent
commands (`clientActionId`) of a revoked session for a grace period — not part of this contract yet.

## 4. Sessions know their device

`auth/login` (Driver and Mobile API) takes an optional `installationId`:

```json
{ "userName": "anna.nowak", "password": "…", "installationId": "uuid" }
```

It is the `installationId` of `mdm/enroll`. The server stores it on the session
(`Session(RefreshHash, SecurityStamp, ExpiresAtUtc, Mobile, InstallationId)`), and `auth/refresh` carries it
over. Sessions of `mdm/account-session` get the installation id of the calling device. An older app sends
none: such a session is treated as a session on an unmanaged device.

Backend #1160: the session also carries `OfficeSignedIn`. The password-change requirement is skipped only
on sessions the office opened (§3.2), never on a session the driver opened with his password.

## 5. Vehicle tablets show no personal data

A device is a vehicle tablet when its kind (`OfficeKind`, else `ReportedKind`) is `tablet`. For a session
bound to such a device (§4):

- `me.modules` holds `driver` at most; `hrDocuments`, `cashPayments`, `cashDisbursements`, `leavePlans` and
  `officeAttendance` are left out,
- `me.modules` additionally holds the marker `vehicleDevice`,
- the endpoints behind personal data answer `403 personal_data_not_on_this_device`: pay (`payroll…`), signed
  documents, the personnel file (`me/documents…`), HR documents, cash payments, leave plans, the HR photo.
  Vehicle documents, trips, messages, shift and the assigned vehicle stay.

App side (implemented): with `vehicleDevice` the app leaves out every personal area of the menu
(`AppSection.personal`: personnel file, HR documents, cash, leave), the "My files" and "My pay" tiles of the
home screen, and pay and signed documents in the profile, also when a personal module still arrives next to
the marker. Trips, messages, vehicle documents and the problem report stay. An app that does not know the
marker ignores it (`AppModule.fromWire`).

Enforcement is on the server because hiding a menu entry protects nothing.

Backend #1160: a session counts as a tablet session only when it carries the tablet's `installationId`
(§4). An app older than this contract sends none, so on a tablet it still gets personal data until it is
updated.

## 6. Passwords (decided 2026-12-17: reset, never readable)

Nearly all of it exists (`administration/driver-accounts`, `POST
{employeeId}/password`): the office **sets a new password** and sees it once. Passwords stay Identity
hashes; nothing readable is stored.

Reasons against storing passwords readable: one leaked database or backup exposes every driver's password
at once, drivers reuse passwords elsewhere, and with §3 the office no longer needs the password to get a
driver into the app — the password is only needed for a driver's own, unmanaged phone.

Additions to the existing reset:

- planners (`driver-phones.use`) may reset the password of driver-app-only accounts from the Driver phones
  page; office accounts stay with `UsersManage`,
- the generated password is short enough to dictate (e.g. three words and two digits; the 12-character
  minimum of the password change stays),
- after the reset the page offers "Send by WhatsApp" (§7),
- every reset is audited.

## 7. Phone number of a device and WhatsApp

- `ManagedDevice.PhoneNumber` (E.164, e.g. `+48600100200`), entered by the office on the device's page and
  shown in both device lists. The app does not report it: Android gives the SIM's number only on some
  networks.
- "Send by WhatsApp" opens `https://wa.me/{number without +}?text={url-encoded text}` in the office
  user's browser. The office user presses send in WhatsApp himself; DynamicONE sends nothing on its own and
  needs no WhatsApp Business API.
- Texts offered: the sign-in details after a password reset (user name and the new password, in the driver's
  language), and a free text.
- Note: the vehicle phone is shared. A password sent to it can be read by the next driver. The reset
  therefore sets `mustChangePassword` by default when the details are sent to a vehicle phone.

## 8. Office screens

Driver phones (planner) and Device management (admin), per device:

- signed-in account (name, since when, last check-in), or "nobody signed in",
- **Sign out** → `account.signOut`,
- the vehicle of the device (§9),
- **Sign in a driver** → pick a driver (the driver assigned to the device's vehicle first) → `account.signIn`,
- phone number, **Send by WhatsApp**,
- command result as for every command.

## 9. Devices belong to vehicles

### 9.1 Pairing

`ManagedDevice.VehicleId` (nullable, fleet vehicle). The office sets it on the device's page; a vehicle
normally has one phone and one tablet, more are allowed. Both device lists show the vehicle's DYNA code and
plate and can be filtered by it; the vehicle's page lists its devices with the signed-in account.

A device without a vehicle (spare phone, office tablet) behaves as before: everything of §2–§8 works, only
§9.2 and §9.3 do not apply.

The app needs nothing for the pairing: it is office master data. (Possible later: the driver confirms the
pairing by tapping the truck's NFC tag, docs/16.)

### 9.2 What the pairing gives at once

- **Sign in a driver** proposes the driver currently assigned to the device's vehicle.
- A mismatch is shown: the account signed in on the device is not the driver assigned to its vehicle
  (the driver who left did not sign out, or a colleague uses the phone).
- §3.2 "sessions on other managed vehicle devices" becomes exact: signing a driver in on the devices of one
  vehicle ends his sessions on the devices of every other vehicle.

### 9.3 Following the vehicle's driver (decided 2026-12-17)

When the planner changes the driver assigned to a vehicle, the server sends to every device of that vehicle
`account.signIn` for the new driver. The phone signs the old driver out first (§3.1), so the phone and the
tablet in the truck always show the driver the planning shows. Ending the assignment without a successor
sends `account.signOut`.

On the first day of an approved leave (docs/31) the server sends `account.signOut` to the devices of the
driver's vehicle.

A device that is offline gets the command with its next check-in; `account.signIn` is renewed while the
assignment stands (its 15 minutes are the life of one command, not of the rule). The server never sends a
sign-in for a driver who is already reported as signed in on that device (§2).

Backend #1160: devices are brought in line at every check-in and at once on assign/unassign. The automatic
sign-in stops for a device after 5 failed tries, after an `unsupported` answer (old app), or after the
office sent a manual account command once the assignment began. No sign-in is sent during a leave.

### 9.4 Tachograph card: a suggestion only (owner, 2026-12-17)

The driver card in the truck's tachograph says who really drives. It never signs anybody in or out by
itself. When the card read in slot 1 of vehicle X belongs to a driver other than the one signed in on the
devices of X, the office sees a suggestion on the device and vehicle pages: "Card of B is in the truck —
sign B in?" One click sends `account.signIn`. The co-driver's card in slot 2 and a withdrawn card suggest
nothing.

Finding (backend code read, 2026-12-17; not checked against live data): the backend holds no card event,
no slot and no card number, and takes no DDD or remote download. The only source is Webfleet: one "driver"
per vehicle, read every 5 minutes and treated as current for 15. It maps to a DynamicONE driver through
`DriverProfile.WebfleetDriverId`, which the office links by hand (Fleet → Webfleet driver matching).

So today the suggestion can only read "Webfleet says B drives X — sign B in?", 5–15 minutes late and only
for drivers the office has linked. A real "card in slot 1" needs slot and card data from Webfleet, a place
to store it, and a card number on the driver. The owner decides whether the approximate suggestion is
enough; nothing of §9.4 is built.

## 10. Tests on the app side

`OfficeAccountSessionsTest`, `DeviceCommandExecutorTest`, `MdmApiContractTest`, `RealApiRepositoriesTest`:
sign-in with the device credential and no password, the already signed-in account is left alone, another
account is signed out first, a refused session changes nothing, an office sign-out keeps unsent actions, a
command id runs once, the check-in names the account, `auth/login` carries `installationId`.
