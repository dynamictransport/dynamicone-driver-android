# 34 — Office-managed accounts on vehicle phones and tablets

Status: proposed 2026-12-17. App side implemented on `feature/office-managed-sessions` (not released).
Backend: nothing of §2–§7 exists yet (checked against `origin/main`, PR #1153).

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

Open decision: §6 (how the office gets a driver's password).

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

1. The account `userId` is already signed in → `succeeded` / `already_signed_in`. Nothing else happens.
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
  `404 command_not_found`,
- hands the session out once → a second call answers `409 account_session_used`,
- refuses an account that is disabled or locked, or that is not a driver when a planner sent the command →
  `403 account_not_allowed`,
- creates the session with `mobile: true` like `auth/login` of the Mobile API, bound to the device (§4),
- ends the account's sessions on **other managed vehicle devices of the same kind** (a driver uses one truck;
  his personal, unmanaged phone is not touched),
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

## 5. Vehicle tablets show no personal data

A device is a vehicle tablet when its kind (`OfficeKind`, else `ReportedKind`) is `tablet`. For a session
bound to such a device (§4):

- `me.modules` holds `driver` at most; `hrDocuments`, `cashPayments`, `cashDisbursements`, `leavePlans` and
  `officeAttendance` are left out,
- `me.modules` additionally holds the marker `vehicleDevice`,
- the endpoints behind personal data answer `403 personal_data_not_on_this_device`: pay (`payroll…`), signed
  documents, the personnel file (`me/documents…`), HR documents, cash payments, leave plans, the HR photo.
  Vehicle documents, trips, messages, shift and the assigned vehicle stay.

App side (**not implemented yet**): with `vehicleDevice` the app hides "My documents", pay and signed
documents on the home screen and in the profile. Until then a tablet shows the entries and the server's
`403` keeps the data away. An app that does not know the marker ignores it (`AppModule.fromWire`).

Enforcement is on the server because hiding a menu entry protects nothing.

## 6. Passwords (open decision)

Asked for: the office can see a driver's password and pass it on.

Recommended instead, and nearly all of it exists (`administration/driver-accounts`, `POST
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

If the owner still wants stored, readable passwords, it needs its own contract: encrypted at rest with a key
outside the database, shown only after re-authentication of the office user, every view audited.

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
- **Sign in a driver** → pick a driver (the driver assigned to the device's vehicle first) → `account.signIn`,
- phone number, **Send by WhatsApp**,
- command result as for every command.

Automatic sign-out (when the planner assigns another driver to the vehicle, or when a leave starts) is a
server rule on top of `account.signOut`. It needs a link between device and vehicle, which `ManagedDevice`
does not have today. Not part of this phase.

## 9. Tests on the app side

`OfficeAccountSessionsTest`, `DeviceCommandExecutorTest`, `MdmApiContractTest`, `RealApiRepositoriesTest`:
sign-in with the device credential and no password, the already signed-in account is left alone, another
account is signed out first, a refused session changes nothing, an office sign-out keeps unsent actions, a
command id runs once, the check-in names the account, `auth/login` carries `installationId`.
