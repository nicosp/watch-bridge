# Host Manager OOBE: first-time setup of a factory-fresh Galaxy Watch3

This file covers the phone side of setting up a watch for the first time. That is the case
where `mgr_watch_info_res` reports `is_initialed_watch: true` (the watch is factory-fresh or
has been reset). It is reverse-engineered from the Watch3 plugin (`gearnplugin.apk`): the
`hostmanager` service process plus the `gearoplugin` setup-wizard UI.

It extends [HOSTMANAGER.md](HOSTMANAGER.md), which covers the normal reconnect of an
already set-up watch. Wire format, framing, the `deviceid` rules and §3 (the steps up to
`mgr_status_exchange_done`) apply here unchanged. This file only lists what differs.

### Markings and citations

* **VERIFIED**: read directly in the plugin code that is cited.
* **INFERRED**: deduced from the phone code. The watch firmware is not available, so anything
  about how the watch reacts is at best INFERRED.
* **UNKNOWN**: listed in §8.

Paths:

* `P:` = `$RE/re/plugin-src/sources/com/samsung/android/hostmanager/`
* `G:` = the same `sources/com/samsung/android/gearoplugin/` (the setup-wizard UI, which runs in the plugin's UI process)
* `R:hm-HostManager` = the re-decompiled `HostManager.java` under `.../scratchpad/hm-HostManager/sources/...` (see HOSTMANAGER.md)

**Implemented** (FINDINGS §58): `HostManagerSession` with `setupMode` (the user chose "Set up
a new watch") runs §7's sequence as the states `OOBE_EXCHANGE` → `OOBE_WAIT_USER` →
`OOBE_FINISHING` → `OOBE_DONE`; `oobeFinish()` is the one-shot release of
`mgr_setupwizard_eula_finished_req`, and `oobeIconTimeout()` moves on when icons never come
(called by `WatchService`). Tested in `HostManagerTests` and by the simulated watch's `oobe`
mode, and it set up a factory-reset Galaxy Watch3 on 2026-12-10 (FINDINGS §71). The vendor the
phone reports during setup matters: some watch apps disable themselves for good unless it is
`samsung` (the ECG/BP app, docs/services/ecg/ECG.md).

---

## 0. Verdict

**Setting up a factory-fresh watch offline works (VERIFIED on a Galaxy Watch3, FINDINGS §71), as
long as Reactivation Lock is OFF on the watch.**

* No step of the phone-side OOBE needs a Samsung server **in order to send the message that
  ends OOBE**. That message is `mgr_setupwizard_eula_finished_req`.
* The EULA text is bundled in the APK as string resources. It is not fetched online.
* The Samsung account step has a Skip button. Restore is only offered when SCloud and an
  account are available. FOTA, CMC and eSIM are optional or LTE-only.
* **The blocker is Reactivation Lock (RL).** If `isReactivationlocked == true` in
  `mgr_watch_info_res`, Samsung's phone never sends the EULA-finished message until a Samsung
  account sign-in plus a server-issued auth code has unlocked the watch. Offline, that is
  impossible. Watch Bridge must refuse to set up an RL-locked watch.

The remaining risk is on the watch side. The watch's OOBE does not depend on
`hmVer` (U-O2, answered 2026-12-14 from the Watch3 firmware R850XXU1DWK2). A `btMac` of `02:00:00:00:00:00` is accepted
(U-O1, answered on a real watch). A test on a real reset watch with RL off settled it: Watch Bridge
set up a factory-reset Galaxy Watch3 on 2026-12-10 (FINDINGS §71), and set it up again when it
moved to a Xiaomi phone on Android 17 (FINDINGS §72).

---

## 1. How the phone gets into OOBE mode

### 1.1 Launch from Galaxy Wearable

This is a hand-off from Galaxy Wearable (GW) to the plugin.

* GW starts the plugin's `G:activity/HMLaunchActivity` with these extras: `device_address` or
  `deviceid`, `launch_mode` (1002/1003/1005/1008/1010), and `pairedByTUHM`.
  * Launch modes that need a connection open `SetupWizardConnectFragment` (`G:activity/HMLaunchActivity.java:167-205,218`).
  * The other modes go straight to `MainInfoActivity`.
* The fragment's `startConnection()` calls
  `HostManagerInterface.getInstance().manageConnectionInfo(this.mDeviceId, 4);`
  (`G:activity/setupwizard/fragment/SetupWizardConnectFragment.java:420`).
* That reaches `startManageConnectionInfo`. On success it records the type:
  `SAPHolder.setHostManagerConnectionType(connType);` (`P:service/HostManager.java:1635`).
  Type 4 is logged as `"conntype is CONNECT_BY_DEVICE_PICKER"` (`:1574`).
* **VERIFIED:** "connect type 4", or one of the setup activities in the foreground, is the
  **only** thing that lets the handshake continue for an initialed watch:
  ```java
  boolean z = (isGearInitialed(deviceId) && mHMConnType == 4) || !socketByDeviceId.isInitialedGear || (socketByDeviceId.isInitialedGear && CommonUtils.isActivityRunning(..., ACTIVITY_NAME_GEAROPLUGIN_SECOND)) || ... ACTIVITY_NAME_TUTORIAL ... ACTIVITY_NAME_UHM_CONNECT ...
  ```
  (`P:service/SAPHolder.java:245-247`)
* Otherwise `HandleWatchInformation` logs `"CM::Gear is first connection!!Stop Json Message"`
  and sends nothing more (`P:jsoncontroller/commands/connectionexchange/HandleWatchInformation.java:267-285`).
  That is what our normal mode does today.
* **For Watch Bridge**, this is a pure phone-side gate. The equivalent is an explicit
  user-initiated "Set up new watch" mode. It must never trigger automatically.

### 1.2 Phone-side effects of `is_initialed_watch == true` (local only)

* `setWearableInitialConnection(deviceId, true)` sets `isInitialedGear = true` and
  `setIsEulaPassed(false)` (`P:jsoncontroller/ConnectionExchangeJSONReceiver.java:1016-1019`).
* It then resets app lists, SOS data, SCS prefs, SCloud auto-backup prefs, notification
  manager and watch-face prefs (`:1025-1033`). **No wire messages.** VERIFIED for
  `handleOOBEInitRequest` (`P:br/SCloudBNRManagerThroughGear.java:959-976`, prefs only).
* `HandleWatchInformation:193-210` clears push prefs and call-forwarding prefs, and starts the
  Galaxy Store `ServerChecker` (needs a server, optional).
  * For voice-call (LTE) models, `initCallForwardingPref` sends NumberSync off messages
    (`:318-335`). These are LTE-only and not needed.

---

## 2. Complete message sequence (initialed watch)

`P→W` means phone to watch. `W→P` means watch to phone.

| # | dir | msgId | notes | status |
|---|---|---|---|---|
| 1 | P→W | `mgr_watch_info_req` | as in HOSTMANAGER.md 3.1 | VERIFIED |
| 2 | W→P | `mgr_watch_info_res` | `is_initialed_watch: true`. Also read `isReactivationlocked`, `sync_required`, `device_contact_count`, `standalone_mode` | VERIFIED |
| 3 | P→W | `mgr_wearable_status_req` (`type:"connect"`) | sent only because connect type is 4 (§1.1) | VERIFIED `HandleWatchInformation.java:249-257` |
| 4 | W→P | `mgr_wearable_status_res` | DeviceStatus XML, including the `deviceFeature` map | VERIFIED |
| 5 | W→P | `mgr_host_status_req` | | VERIFIED |
| 6 | P→W | `mgr_host_status_res` (secureSend) | as HOSTMANAGER.md 3.5 | VERIFIED |
| 7 | W→P | `mgr_status_exchange_done` (`result:"connect"`) | | VERIFIED |
| 8 | P→W | `mgr_wearable_ready_for_restore_req` | for an initialed watch it is sent **right away, whatever `sync_required` is** (see 2.1) | VERIFIED |
| 9 | W→P | `mgr_wearable_ready_for_restore_res` | the phone broadcasts `SAPCONNECT` to its UI (`ConnectionExchangeJSONReceiver.java:1137-1153`) | VERIFIED |
| 9a | P→W | `mgr_sync_time_zone_req` (+ `mgr_clocks_get_datestring_req`) | from `TimeJSONReceiver` / HomeScreen on ready_for_restore_res, same as normal mode | VERIFIED (HOSTMANAGER.md 3.8) |
| 10 | P→W | `mgr_apps_info_req {deviceid, locale}` | when `sync_required` is 1 or 2 and the watch is initialed (`:604-605`). If `sync_required` is 0, the phone runs "initial done" (step 14) directly (`:600`). | VERIFIED |
| 11 | W→P | `mgr_apps_info_res` | clock/wapp/font/ime/widget lists plus setting files (`HandleAppsInfoList.java`) | VERIFIED |
| 12 | P→W | `mgr_apps_icon_req {deviceid, sync:"all"}` **or** the full-resource variant (see 2.2) | `HandleAppsInfoList.java:66,70`; `ConnectionExchangeJSONReceiver.java:1216-1233` | VERIFIED |
| 12b | P→W | `mgr_clocks_order_req {deviceid}` | `HandleAppsInfoList.java:77`. If `sync_required` is 2, "initial done" also runs here (`:72`). | VERIFIED |
| 13 | W→P | `mgr_apps_icon_res` | Then `handleAfterAppsIconReceived` broadcasts `"MGR_APPS_ICON_RES"` (`:1235-1239`). **The setup UI waits for exactly this broadcast** before it shows the Terms screen (`SetupWizardConnectFragment.java:120-145, 430-455`). | VERIFIED |
| 14 | P→W | "initial done" bundle: `mgr_apps_order_req`, `mgr_widgets_order_req` (if `support.widgets`), runestone tunnel (secure), `mgr_clocks_order_req`, `mgr_sync_init_setting_req` (secure, `isfrominitial:true`), SOS agreement tunnel | `handleInitialDone` `:656-671`, triggered for `NORMAL_FULL_SYNC` once the icons arrive (`:1244-1245`) | VERIFIED |
| 15 | W→P | `mgr_sync_init_setting_res` (+ order responses) | ready_for_restore was already sent, so the phone only broadcasts `DATA_EXCHANGE_FINISHED` (`HandleSyncInitSetting.java:51-57`) | VERIFIED |
| — | phone UI | Terms & Conditions screen, CDM association, permissions | local. The EULA text comes from APK strings: `context.getString(R.string.setupwizard_tnc_eula_detail_01_01)` … (`G:activity/setupwizard/util/SetupWizardUtils.java:393-406`) | VERIFIED |
| 15a | P→W | `mgr_host_message_delivery_req` → `to:"com.samsung.tizen.samsung-account.ui"`, inner `samsung_account_login_info {userid:""}` (secure) | only if the watch has `support.samsung.account` and the phone is not signed in (`G:.../SetupWizardTncFragment.java:510-524`; `P:service/IUHostManager.java:4058-4060`; `P:service/samsungaccount/SamsungAccountController.java:466-526`, bad code). It tells the watch's SA UI that the phone has no account. | VERIFIED (sending); effect on the watch INFERRED |
| 16 | P→W | **`mgr_app_user_agreement_req {deviceid, data:{"S-Voice":true,"ErrorLog":<bool>,"HERE":<bool>}}`** | via app code 7004 (see 2.3) | VERIFIED |
| 17 | P→W | **`mgr_setupwizard_eula_finished_req {deviceid, isOld:1, btMac:<phone BT MAC>}`** | via `sendEULAFinishMessage` (see 2.3). **This is the message that ends OOBE.** | VERIFIED (phone side) |
| 18 | W→P | `mgr_setupwizard_eula_finished_res {deviceid, isOld}` | The phone runs `setIsEulaPassed(true); notifyNewDeviceAfterOOBE(deviceId);` (`ConnectionExchangeJSONReceiver.java:345-348`). Its other reactions are in step 19. | VERIFIED (phone side) |
| 19 | P→W | `mgr_host_message_delivery_req` with `to:"com.samsung.clocksetting.service"` and data `{"msgId":"gear_setting_mirroring_sync_req","category":"all","action":"fullsync"}` | on EULA-finished res: `SettingManager.getInstance().sendToWMS("all", "fullsync", null, null, null, null);` (`P:jsoncontroller/SettingsJSONReceiver.java:478-484`; `P:setting/SettingManager.java:574-584,658-688`; appId `SettingConstant.java:293`). It asks the watch to mirror all of its settings to the phone. | VERIFIED; optional (INFERRED) |
| 20 | P→W | (optional UI pages) Accessibility page `settingSync` mirror messages, restore page, contacts, battery-optimisation, mobile plan | see §3; the pages come after step 17 | VERIFIED (UI) |
| 21 | phone | `SetupWizardCompleteActivity` broadcasts `ACTION_OOBE_FINISHED` (`G:activity/setupwizard/SetupWizardCompleteActivity.java:118`) | local / GW hand-off. **No wire message.** | VERIFIED |

### 2.1 Step 8: ready_for_restore is sent immediately for an initialed watch

`StatusExchangeDone` does the following for an initialed watch:

* It clears the local data (`clearDataFolder`, `hasCurrentDeviceDataFiles = false`, `:137-141`).
* This means **the reset-needed trap is skipped**. The trap requires `!isGearInitialed` (`:146`).

Then it branches on `sync_required`:

* **0**: `... && !isGearInitialed` is false, so it sends `MGR_WEARABLE_READY_FOR_RESTORE_REQ` (`:200-203`).
* **1 or 2**: `if (!isGearInitialed) {GetInitialDataRequest} else { ... MGR_WEARABLE_READY_FOR_RESTORE_REQ ... }` (`:205-213`).
* **-1 with no data files**: sends `MGR_WEARABLE_READY_FOR_RESTORE_REQ` (`:216-219`).

In OOBE the order is therefore reversed compared with a normal full sync: ready_for_restore goes
first, then `apps_info` and the icons.

Other things `StatusExchangeDone` does at this point:

* `requestTokenFromHM` (`:133`) does nothing without the watch feature `scs` and the 3G setting
  (`SamsungAccountController.java:196-204`).
* On Samsung phones that are not signed in, it sends the dangerous SA logout. **Do not copy
  this** (HOSTMANAGER.md §6).
* Wi-Fi profile push `sendWifiData` (`:173`) is optional.

**INFERRED:** a factory watch reports `sync_required` 1 or 2.

* With 0, the setup UI would never get `MGR_APPS_ICON_RES`. Its `SAPCONNECT` handler only
  advances `if (HostManagerInterface.getInstance().getIsEulaPassed())` (`SetupWizardConnectFragment.java:93`), and that is false here, so OOBE would hang.
* Our implementation should cope with any value. If 0 or -1 arrives, send `mgr_apps_info_req`
  anyway, or go straight to the terms step. Which is right is **U-O3**.

### 2.2 Step 12: the icon request and "full resource"

`requestAppsIconRequest` (`P:jsoncontroller/ConnectionExchangeJSONReceiver.java:1216-1233`) has two paths.

**Path A: EULA not passed and the watch has `support.fullresource.request`**
(`GlobalConst.java:146`). The phone does **not** send `mgr_apps_icon_req`. Instead it:

* sends `mgr_watchResourceSend_req {deviceid, ismdm}`, where `JSONUtil.java:258` has
  `"boolean ismdm"` (`P:watchface/messenger/WatchFaceResourceMessenger.java:527-534`), and starts a 120 s timer;
* sends `{"msgId":"mgr_get_app_icon_req","packageName":<watch-face class>,"className":<same>}` via app code 9101 (`R:hm-HostManager HostManager.java:2491-2493` sends `data` raw);
* waits for the internal broadcast `OOBE_FLOW_CONTINUE_REQUEST`. The resource transfer sends it
  on success, or after 10 failures or timeouts (`WatchFaceResourceMessenger.java:545-582`).

The resources arrive over the SAP **file-transfer** service. That broadcast then calls
`handleAfterAppsIconReceived`.

**Path B: otherwise.** The phone sends `mgr_apps_icon_req {deviceid, sync:"all"}`.

**For Watch Bridge:** the full-resource transfer only fills the phone's own UI caches (watch-face
previews). It is optional for the watch (INFERRED). Send `mgr_apps_icon_req {sync:"all"}`, or
skip icons entirely. The watch's EULA-finished handler does not depend on it (**U-O4**, answered 2026-12-14 from the Watch3 firmware R850XXU1DWK2). On timeout,
move on.

### 2.3 Steps 16–17: the end-of-terms messages

`TncEndManager.sendEulaFinishMessageToWatch()` (`G:activity/setupwizard/tnc/TncEndManager.java:629-637`):

```java
HostManagerInterface.getInstance().sendJSONDataFromUHM(mBTAddress, 7004, mSendingData);
HostManagerInterface.getInstance().sendEULAFinishMessage(mBTAddress);
...setIsFirstConnection(false); ...PREF_KEY_IS_EULA_NEEDED "false"; ...PREF_KEY_IS_SETUPWIZARD_COMPLETE "true";
BroadcastHelper.sendBroadcast(mActivity, new Intent(GlobalConstants.ACTION_EULA_FINISHED));
```

**Code 7004 → `mgr_app_user_agreement_req`**

* Routed as `case 7004: SettingsJSONReceiver.getInstance().sendJsonUserAgreementRequestToGear(data, deviceID);` (`R:hm-HostManager HostManager.java:2438-2440`).
* For Tizen 3.0 or later it sends `JSONUtil.toJSON(JSONUtil.HMMessage.MGR_APP_NEW_USER_AGREEMENT_REQ, deviceID, jSONObject)` (`P:jsoncontroller/SettingsJSONReceiver.java:2173-2176`).
* The enum is `MGR_APP_NEW_USER_AGREEMENT_REQ("mgr_app_user_agreement_req", "String deviceid", "JSONObject data")` (`P:jsonmodel/JSONUtil.java:94`). `data` is a **nested JSON object**, not a string.
* `mSendingData` is built in `setSamsungOptionalItems` (`TncEndManager.java:477-491`):
  * `data.put("S-Voice", true);` always.
  * `"ErrorLog"` = the "send diagnostic data" checkbox.
  * `"HERE"` = the HERE-platform checkbox.
* China variant: also `China_Mobile`, `China_Telecom`, `China_Unicom` (`:434-451`).
* **Safe values:** `{"S-Voice":true,"ErrorLog":false,"HERE":false}`.
* The watch replies `mgr_app_user_agreement_res {deviceid}` (`JSONUtil.java:96`). The phone only acks it (HOSTMANAGER.md §4).

**`sendEULAFinishMessage` → `mgr_setupwizard_eula_finished_req`**

* `P:service/HostManager.java:2434-2444`:
  `ConnectionExchangeJSONReceiver.getInstance().setupWizardEULAFinish(BluetoothAdapter.getDefaultAdapter().getAddress(), deviceId); SettingManager.getInstance().reset(); SamsungAccountController.getInstance().sendUserData(deviceId);`
  * `SettingManager.reset()` only deletes local XML (`P:setting/SettingManager.java:88-97`).
  * `sendUserData` does nothing without an SA token (`SamsungAccountController.java:253-259`).
* The builder:
  `JSONSender.getInstance().sendNotSecureMessage(JSONUtil.toJSON(JSONUtil.HMMessage.MGR_SETUPWIZARD_EULA_FINISHED_REQ, deviceID, 1, btMac).toString());`
  (`P:jsoncontroller/ConnectionExchangeJSONReceiver.java:1103-1106`)
* The enum is `("mgr_setupwizard_eula_finished_req", "String deviceid", "int isOld", "String btMac")` (`JSONUtil.java:177`). It is sent with plain `send`, not secure.

| field | value |
|---|---|
| deviceid | watch BT MAC |
| isOld | int `1`, always (a literal) |
| btMac | phone BT MAC from `BluetoothAdapter.getAddress()`. On Android 6+ a normal app gets `02:00:00:00:00:00`, which the watch accepts (**U-O1**, answered). |

**Which path sends it.** `checkNextStepAndLaunch()` (`TncEndManager.java:366-377`):

```java
boolean z = !isReactivationLocked();
if (z) { sendEulaFinishMessageToWatch(); }
if (z && SamsungAccountUtils.isSignedIn(mActivity)) { launchNextActivity(); } else { SetupWizardLaunchUtils.launchSALoginActivity(...); }
```

* If RL is **off**, the EULA-finished message goes out **before** any Samsung-account page.
  The SA page that follows only offers sign-in or **Skip**. Skip calls
  `launchNextActivity(false)` (`G:.../SetupWizardSALoginWithReactivationLockFragment.java:221-231`).
* If RL is **on**, EULA-finished is only sent from `doEULAFinishProcess()`. That runs after
  `ACTION_GEAR_UNLOCK_COMPLETED` with `result == "success"` (`:104-137, 538-562`), which needs an SA
  sign-in (`startRLUnlockProcess`: `SAWebViewActivity` on non-Samsung phones, `:322-338`) and
  `procHandleReactivationLock(...)` (`:774-788`). That is a server-issued auth code followed by
  `mgr_reactivationlock_unlock_req`.
* `isReactivationLocked()` reads the `isReactivationlocked` value stored from `mgr_watch_info_res`
  (`TncEndManager.java:506-511`; stored at `HandleWatchInformation.java:157-159`).

### 2.4 Before the Terms screen (phone UI only, VERIFIED)

`TncEndManager.init` (`:222-253`) does two things:

* It asks SCloud for backups (`getCloudBNRInfo()`, server) when `bnrPhase < 2`.
* When the watch supports SCloud BnR, it runs `doReset()` → `startReset()` → `ResetManager.ResetStart()`.

**`ResetManager` is phone-local despite its name.**

* It uninstalls the *phone-side* companion packages it recorded, deletes the local backup
  folder and clears prefs (`P:br/ResetManager.java:63-77,134-180`).
* The log line `"step 1. send reset message"` has no send behind it.
* The file contains no `JSONSender` call.

`finishTncProcess` (`:286-321`):

* It waits up to 60 s for the SCloud query or reset to finish, then gives up (`timerRunnable`, `:207-220`).
* `sendFOTAStart` broadcasts `com.sec.android.app.secwmanagersetupwizard.WSETUPWIZARD_COMPLETE` and kicks the phone-side FOTA agent (`G:util/HostManagerUtils.java:214-221`). This is optional.
* `requestWatchCMCSetting(…,0,"on")` (`SetupWizardTncFragment.java:486-497`) only sends `mgr_watch_cmc_register_req` when the phone supports Samsung CMC (`P:service/IUHostManagerCMCImpl.java:67-77`). It is never sent from a non-Samsung phone.

---

## 3. Mandatory vs optional (for the watch to leave OOBE)

| step | needed? | basis |
|---|---|---|
| 1–7 handshake (watch_info, wearable_status, host_status_res) | **mandatory** | same as normal mode. The watch drives 5 and 7. |
| 8 `mgr_wearable_ready_for_restore_req` | **very likely mandatory** | sent on every path (VERIFIED). The watch reaction is INFERRED (HOSTMANAGER.md U1). |
| 10–13 apps_info + icons | probably optional for the watch; phone UI only | INFERRED. They fill phone caches. **U-O4** |
| 14 "initial done" incl. `mgr_sync_init_setting_req` | **recommended** | this is what pushes time zone, date, 12/24 h, locale and SOS defaults to a factory watch (`isfrominitial:true`). Without it the watch keeps factory time and locale until it gets the `mgr_sync_time_*` messages (INFERRED). |
| 15a `samsung_account_login_info {userid:""}` | optional, probably harmless | INFERRED: it lets the watch's SA UI skip. **U-O5** |
| 16 `mgr_app_user_agreement_req` | **send it** (cheap, no server) | always sent just before 17 (VERIFIED). Whether the watch requires it is unknown. |
| 17 `mgr_setupwizard_eula_finished_req` | **mandatory**: it ends OOBE | the only phone message tied to "setup done". Its response flips the phone's `isEulaPassed` (VERIFIED). The watch-side effect is INFERRED. |
| 19 settings `fullsync` mirror request | optional | phone UI cache |
| Samsung account sign-in | **skippable** (Skip button) | VERIFIED `SetupWizardSALoginWithReactivationLockFragment.java:221-231` |
| SCloud restore (page 2006) | **skippable**; only offered with SA token + network | VERIFIED `TncEndManager.java:379-411`, `isSCLoudBNRAvailable` |
| Accessibility / move contacts / battery-opt / mobile plan pages | optional UI. Accessibility sends `settingSync` mirrors; the others send nothing | VERIFIED (grep of the fragments) |
| FOTA check, CMC, Galaxy Store server check, Firebase analytics | optional / server | VERIFIED |

---

## 4. Server or account dependencies

| item | where | needs server? | skippable while still completing setup? |
|---|---|---|---|
| EULA / privacy text | APK strings (`SetupWizardUtils.java:393-406`) | no | n/a (show our own notice) |
| Samsung account sign-in / SA token to watch | `SetupWizardTncFragment.java:510-524`, SA fragment | yes | **yes** (Skip; not signed in → `userid:""`) |
| **Reactivation Lock unlock** | SA fragment `:322-338, 774-788` | **yes (SA + auth code)** | **NO.** The phone withholds EULA-finished. **Setup is impossible offline if RL is on.** |
| SCloud backup list / restore | `getCloudBNRInfo`, `startSystemRestore(…,99)` | yes | yes (not shown without SA) |
| FOTA "setup wizard completed" | `HostManagerUtils.sendFOTAStart` | yes (phone-side agent) | yes |
| Galaxy Store / app tips | `ServerChecker` / `ClientChecker` (`HandleWatchInformation.java:203-207`) | yes | yes |
| eSIM / mobile plan (LTE models) | `ActivityLauncher.isLaunchMobilePlanInOOBE`, `esim2*` | yes (SGC) | yes for BT models. LTE models: skip, never send profile changes. |
| CMC | `IUHostManagerCMCImpl` | yes | yes (not sent from non-Samsung phones) |
| Knox | only reported in watch_info_res | no messages | n/a |
| Mandatory firmware update | none found in the OOBE path. FOTA is only kicked *after* EULA. | — | INFERRED: not mandatory phone-side. The watch side is **U-O6**. |

---

## 5. Destructive or risky messages in this flow

| msgId / action | where in Samsung's OOBE | risk | safe choice |
|---|---|---|---|
| **`mgr_reset_device_req`** (code 5016) | "Reset your watch" popup OK button: `sendJSONDataFromUHM(..., 5016, "")` (`SetupWizardConnectFragment.java:479-496`) → `MGR_RESET_DEVICE_REQ` (`R:hm-HostManager HostManager.java:2216-2218`). Shown when a **set-up** watch reaches the OOBE UI without saved data (`WEARABLE_RESET_NEEDED`). | factory reset | **never send.** OOBE mode must start only when `is_initialed_watch == true`. If the watch is not initialed, drop back to normal mode. |
| `mgr_factory_reset_device_req` | not in the OOBE path | factory reset | never send |
| `mgr_reactivationlock_unlock_req` / `_set_req` | RL branch only | lock / account link | never send. Refuse RL-locked watches. |
| `mgr_3g_connection_setting_req` (SA tokens), `samsung_account_logout` | `StatusExchangeDone:133-136` on Samsung phones | wipes or changes tokens | never send |
| `samsung_account_login_info` | step 15a | links an account only if `userid` is non-empty | if sent at all, only with `userid:""` |
| `mgr_restore_start`, `bnr_*`, `startSystemRestore` | restore page | half-restored watch | never send |
| `mgr_esim2*` | mobile-plan page (LTE) | profile loss | never send |
| `mgr_wearable_auto_pairing_req` | Circle receiver | pairs a headset | never send |
| `mgr_setupwizard_eula_finished_req` | step 17 | **irreversible end of OOBE** with our `btMac`. A wrong `btMac` could, if the watch stores it, leave the watch bound to a wrong host address (**U-O1**). | send exactly once, only after steps 1–15 succeeded and the user confirmed. Use the real phone MAC if obtainable. |

**Half-configured states.**

* Losing the link before step 17: the watch should still report `is_initialed_watch: true` on
  the next connect, so OOBE can simply restart from step 1 (**VERIFIED** on a Galaxy Watch3,
  2026-12-10: after a force-stop at "ready to finish", setup ran again from the start; FINDINGS §71).
* Losing the link after step 17 but before step 18: on the next connect, check `is_initialed_watch`.
  If it is false, run normal mode. If it is true, send 16–17 again.

---

## 6. End of OOBE and the next reconnect

* The watch answers `mgr_setupwizard_eula_finished_res`. The phone marks the device
  "EULA passed" and "setup-wizard complete", clears "first connection", and broadcasts
  `ACTION_EULA_FINISHED`, then later `ACTION_OOBE_FINISHED` (VERIFIED, phone prefs and broadcasts).
* **Next reconnect (INFERRED):**
  * `mgr_watch_info_res` reports `is_initialed_watch: false`, and probably `sync_required` 0.
  * The normal HOSTMANAGER.md §3 flow runs.
  * The Samsung phone now holds data files (`apps_info` was stored in step 11), so its
    reset-needed trap does not fire. Watch Bridge skips that trap anyway.
* There is no separate "commit" message. `mgr_initial_done` is internal and never on the wire
  (HOSTMANAGER.md 3.9).
* The watch also defines `mgr_first_connection_res {deviceid, data:boolean}`, which the phone
  uses to set the initialed flag (`ConnectionExchangeJSONReceiver.java:987-997`). No phone code
  sends a `_req` for it, so it is presumably unsolicited from the watch. Handle it like
  `is_initialed_watch` (**U-O8**: the Watch3 never sends it; the name does not occur in its firmware, answered 2026-12-14 from the Watch3 firmware R850XXU1DWK2).

---

## 7. Minimal offline sequence for Watch Bridge (implemented)

Preconditions:

* The user explicitly chose "Set up new watch".
* BT pairing and the SAP link already exist. Those are a different layer, outside this file.
* `mgr_watch_info_res.is_initialed_watch == true`.
* **`isReactivationlocked != true`**. Otherwise stop and tell the user that RL needs Samsung's servers.

```
P→W mgr_watch_info_req                        (as normal mode)
W→P mgr_watch_info_res                        is_initialed_watch=true, RL=false
P→W mgr_wearable_status_req  type=connect
W→P mgr_wearable_status_res / mgr_host_status_req
P→W mgr_host_status_res      (secure)
W→P mgr_status_exchange_done result=connect
P→W mgr_wearable_ready_for_restore_req        (immediately, any sync_required)
W→P mgr_wearable_ready_for_restore_res
P→W mgr_sync_time_zone_req, mgr_only_sync_date_time_req, mgr_sync_time_1224_time
P→W mgr_apps_info_req {deviceid, locale}      (if sync_required 1/2; optional otherwise)
W→P mgr_apps_info_res
P→W mgr_apps_icon_req {deviceid, sync:"all"}  (optional; time out after ~120 s)
W→P mgr_apps_icon_res
P→W mgr_apps_order_req, mgr_clocks_order_req  (optional)
P→W mgr_sync_init_setting_req (secure, isfrominitial=true, +300 ms)
W→P mgr_sync_init_setting_res
--- show our own notice; user confirms ---
P→W mgr_app_user_agreement_req {deviceid, data:{"S-Voice":true,"ErrorLog":false,"HERE":false}}
W→P mgr_app_user_agreement_res                (ack)
P→W mgr_setupwizard_eula_finished_req {deviceid, isOld:1, btMac:<phone MAC>}
W→P mgr_setupwizard_eula_finished_res
→ switch to normal-mode handling. Verify by reconnecting: watch_info_res is_initialed_watch must be false.
```

While this runs, answer every watch-initiated request from HOSTMANAGER.md §4 as usual.

Implementation notes. Do not change the normal mode.

* Done as constructor flags on `HostManagerSession` (`setupMode`, `allowUnknownLock`). In that
  mode the guard allows exactly `mgr_setupwizard_eula_finished_req` (once) and
  `mgr_app_user_agreement_req`.
* Setup is refused when the watch reports Reactivation Lock on, and also when it doesn't report
  the lock state at all (unless `allowUnknownLock`), state `STOPPED_LOCKED`.
* `mgr_first_connection_res {data:true}` (U-O8: never sent by a Watch3) is treated
  like `is_initialed_watch`.
* Below Tizen 3.0 (or when the version is unknown) the agreement goes out in the legacy flat
  form `{S-Voice, FMD&FMG, ErrorLog}`; from 3.0 the nested `data` object without HERE.
* With `sync_required` 0 or -1, setup skips the apps and icons and goes straight to the initial
  settings (our choice for U-O3).
* `mgr_eula_screen_launched_req` stays forbidden. The plugin never sends it: code 5015 exists
  (`R:hm-HostManager HostManager.java:2210-2213`), but no plugin UI calls it. GW may.
* All other FORBIDDEN entries stay forbidden, `mgr_reset_device_req` in particular.
* Normal mode must keep stopping on `is_initialed_watch`.
* After that stop the app offers **Set up** on its main screen (`canOfferSetup()`: stopped on a
  reset watch, not in setup mode, Reactivation Lock not reported on). Only the user's tap acts: it
  marks that watch for setup and reconnects, so the next connection runs in setup mode with all
  the checks above and the Finish confirmation. Normal mode itself still sends nothing more.

---

## 8. UNKNOWNs

* **U-O1** (answered 2026-12-13) Does the watch validate or store `btMac` from
  `mgr_setupwizard_eula_finished_req`, and does `02:00:00:00:00:00` break anything? No: new-watch
  setup finished on a real Galaxy Watch3 from a Xiaomi phone on Android 17 (FINDINGS §72), where
  Watch Bridge, a normal app, can only get `02:00:00:00:00:00` from `BluetoothAdapter.getAddress()`.
  Samsung's own plugin gets the same value on non-Samsung phones.
* **U-O2** (answered 2026-12-14 from the Watch3 firmware R850XXU1DWK2, w-manager-service) Does the watch gate OOBE on `hmVer`, or on HostStatus `vendor` / `support.*` values? No. `hmVer` is only stored (`db/wms/host_status/gm_version`); a change starts a store update check. The HostStatus values enable or disable single watch apps (HOSTMANAGER.md U9), not OOBE. The watch's setup wizard (b2-setup-wizard) waits only for `db/wms/gm_setupwizard_eula_finished` (from its strings, INFERRED).
* **U-O3** The `sync_required` value a factory watch reports, and what the watch expects when it is 0 or -1. Partly answered 2026-12-14 from the Watch3 firmware R850XXU1DWK2 (`handle_mgr_watch_info_req`): it is `db/wms/full_sync_checker`, forced to 2 when the phone's `locale` changed the watch language; EULA-finished sets it to 0, and 0 lets the watch reach its connected point. The factory default is not in the image (still open). -1 is not produced by the watch.
* **U-O4** (answered 2026-12-14 from the Watch3 firmware R850XXU1DWK2, `handle_mgr_setupwizard_eula_finished_req`) Does the watch need `mgr_apps_info_req` / `mgr_apps_icon_req` (or the full-resource
  transfer) before it accepts EULA-finished? No. The handler needs only `isOld` (an int; 1 also sets `db/wms/motion_support`) and `btMac`; without either it drops the message silently. It then sets `gm_setupwizard_eula_finished`, sets `full_sync_checker` to 0, adds `btMac` to `db/wms/eula_passed_devices`, answers `mgr_setupwizard_eula_finished_res`, and marks itself connected.
* **U-O5** What `samsung_account_login_info {userid:""}` does on the watch, and whether leaving it out makes the watch show its own SA screen and wait.
* **U-O6** Whether the watch itself forces a firmware check, Wi-Fi, a watch-side Samsung-account or
  terms screen, or a "continue on phone" timeout during OOBE. Partly answered 2026-12-14 from the strings of b2-setup-wizard (Watch3 firmware R850XXU1DWK2): its FOTA and Wi-Fi steps belong to the standalone (no-phone) path; with a phone it finishes when `db/wms/gm_setupwizard_eula_finished` turns true. Not decompiled.
* ~~**U-O7**~~ Answered (2026-12-10, Galaxy Watch3): OOBE restarts after a lost link before EULA-finished.
* **U-O8** (answered 2026-12-14 from the Watch3 firmware R850XXU1DWK2) When the watch sends `mgr_first_connection_res`: never on a Watch3; the name is not in its firmware. Its "new" signal is `is_initialed_watch` in `mgr_watch_info_res`, which is true when the phone's `btMac` is not in `db/wms/eula_passed_devices`: a reset watch, or a watch set up from a phone that sent another `btMac` (FINDINGS §72).
* **U-O9** What the watch does with the `mgr_app_user_agreement_req` flags (S-Voice, ErrorLog/diagnostics, HERE) and whether it is required. From the strings of w-manager-service (2026-12-14): they go to `db/wms/user_agreement/svoice`, `db/wms/user_agreement/errorlog` and `db/location/heremaps/UserConsent`. EULA-finished does not depend on it (U-O4). The handler itself was not decompiled.
* **U-O10** Watch behaviour when RL is on and the phone sends EULA-finished anyway. Not to be tested: it risks locking the watch further.
* **U-O11** The Galaxy Wearable hand-offs that the plugin assumes but that are not visible here:
  * the BT/CDM pairing;
  * the `launch_mode` values;
  * whether GW sends `mgr_eula_screen_launched_req` (5015) or its own terms;
  * the receivers of `ACTION_EULA_FINISHED` (`android.intent.hostmanager.action.EULA_FINISHED`), `ACTION_OOBE_FINISHED` (`com.samsung.android.wearable.action.ACTION_OOBE_FINISHED`), `com.samsung.android.hostmanager.FIRST_CONNECTION_COMPLETED` and `com.samsung.android.app.watchmanager.widget.SAPCONNECT`;
  * the AIDL calls `IUHostManagerInterface.sendEULAFinishMessage` (txn 49), `getIsEulaPassed` (48), `setIsFirstConnection` (73) and `manageConnectionInfo`.

  The plugin defines none of these receivers, so they presumably live in GW.

**Verification plan.** It needs a watch that may be reset and that has **RL turned OFF first**.
1. Run §7 with logging of every W→P msgId.
2. Stop before EULA-finished once, reconnect, and confirm that OOBE restarts (U-O7).
3. Then complete it and confirm that the next reconnect reports `is_initialed_watch: false`.

   Steps 2 and 3 done on 2026-12-10 with a Galaxy Watch3 (FINDINGS §71): setup restarted, and
   after EULA-finished the watch reconnected as a set-up watch. The watch only opened the host
   manager once the phone had run the `/system/bcmservice` feature exchange
   (docs/services/bcm/BCMSERVICE.md).
