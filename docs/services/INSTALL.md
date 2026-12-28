# Installing a watch face or app file

Galaxy Wearable installed Galaxy Store downloads on Tizen watches by sending the package
file to the watch; the watch checks and installs it. Samsung's store for these watches
stopped all downloads on 30 September 2025, so Watch Bridge offers the same mechanism for
package files a user already has (`.tpk` native, `.wgt` web; watch faces are either).
On a Galaxy Watch3 in December 2026 the store app on the watch still opened and listed watch
faces (no apps), but installing needs a Samsung account signed in on the watch, which only
Samsung's phone apps provide, so it asked to connect the phone (FINDINGS §71).
Code: `TizenPackage.java` (reading a package), `HostManagerSession.installRequest` and the
`Installs` callbacks (the exchange), `app/.../PackageInstall.java` (the app side) and
`InstallActivity` (main screen button "Install a watch app or face file"; also opened for a
`.tpk`/`.wgt` file opened or shared from a file manager or browser).
After the watch installs a file, Watch Bridge keeps it as `files/packages/<package>.<tpk|wgt>`,
one per package, for the watch backup (`KeptPackages`, `BackupActivity`); a failed install's copy
is deleted. Samsung kept its copies the same way, in `PM_backup/`.
Status: matches all five plugins and the simulated watch. **Works on a real Galaxy Watch3**
(2026-12-10, FINDINGS §71): a 2017 Galaxy Store web face (`.wgt`, 101 KB) installed in about
9 s and could then be chosen on the watch. An app, Camera Controller (`.tpk`), installed too
(2026-12-28). Other watches are not tried yet.

Paths below are under `private/re/`. **W3** = `plugin-src/sources/com/samsung/android/hostmanager/`
(Galaxy Watch3 plugin); **R** = the same tree in `gearrplugin-src` (Watch Active2).

## 1. The exchange

All messages are host-manager JSON on `/system/hostmanager` (ch 103), sent plain
(`sendNotSecureMessage`), with the usual `00 00` framing (HOSTMANAGER.md).

```
Phone (host manager)                                          Watch
 1 mgr_wapps_install_req {deviceid, packageName:"null", appData:"null",
                          from_where, filePath, reqID}    ─▶
                                                          ◀─ 2 mgr_wapps_install_data_req {deviceid, result:<reqID>, reason}
 3 the file, over SAFT from the host manager's own agent  ─▶
                                                          ◀─ 4 mgr_wapps_install_res {returncode, reqId, packagename, isclock, errorcode, …}
 5 mgr_apps_order_req (refresh the app list)              ─▶
```

1. `PMJSONSender.requestInstallApkToWearable` (W3 PMJSONSender.java:284-306). Same in all five plugins.
   | field | value |
   |---|---|
   | `packageName`, `appData` | the literal string `"null"` |
   | `from_where` | 1 Galaxy Store (also Samsung's install-from-file path, `installWGT`), 2 other source (Samsung's retry), 3–8 restore, retail, auto-update, watch face, external app (GlobalConst.java:274-281). Watch Bridge sends 1. |
   | `filePath` | the **phone's** path of the file: Samsung's is `<filesDir>/PM_backup/{wgt,tpk}/<devType>/tizenapp_<ms>_<name>` (R PMInstallRequestManager.java:514-545) |
   | `reqID` | `requestId_<currentTimeMillis>` (R PMUtils.java:1012-1017) |
2. The watch asks for the file; `result` carries the request id (W3 PMJSONReceiver.java:254-256 →
   PMJSONSender.sendFileForAppInstall :161). The phone doesn't read `reason`.
3. `SAFileTransfer.send(peer, path)` on the host manager's binding (W3 HMSAPSASocket.java:395-411):
   SAFT `peerId` = the watch's host-manager agent, `containerId` = ours, `fileName` = the
   basename, `filePath` = the phone path (docs/services/SAFT-WIRE.md). Samsung switches
   to Wi-Fi Direct above 10 MiB when the watch has it (a UI policy); Watch Bridge always uses
   Bluetooth for installs (its optional Wi-Fi Direct link carries only the gallery and music
   transfers, ../../re/WIFI-DIRECT.md §9). Nothing is sent when the transfer ends (PMFileTransListener.java:156-191).
4. `returncode` 1 = installed (W3 PMJSONReceiver.java:500); anything else failed, with the
   watch's own `errorcode` (7000–9999: watch-side failure; 9029: Samsung resyncs its lists).
   `isclock` true = a watch face. A result without our request id (an update the watch started
   itself) isn't ours.
5. Samsung asks for the app order after every result.

`mgr_wapps_uninstall_req` stays in `HostManagerSession.FORBIDDEN`: it is sent only to remove a
watch face or an app the user installed, after a confirmation on the phone (Watch faces screen:
`HostManagerSession.removeFace`, ../hostmanager/WATCHFACES.md; Apps and tiles screen: `removeApp`,
../hostmanager/HOSTMANAGER.md). Preinstalled ones, the face showing and the task manager are never
uninstalled. Watch-initiated store
requests `mgr_companion_apk_download_req` and `mgr_master_app_deeplink_req` are ignored.
`mgr_install_host_app_req` is the Store's "Show on phone" (`CompanionAppManager.handleInstallHostAppRequest`):
`GearApps://Watch` and other `GearApps://` links open Galaxy Store's watch section
(`samsungapps://GearMain/6` and `/0`, as Samsung's `openGalaxyAppStoreFromGearStore`),
`samsungapps://`, `market://` and `https://` links open as they are, and when nothing on the phone
opens the link (Galaxy Store comes only on Samsung phones) a notification says to use the Store on
the watch. Samsung's web store for other phones lives inside Galaxy Wearable and isn't rebuilt.
The watch always gets `mgr_install_host_app_res {result:"true"}`, as from Samsung. `mgr_watchface_install_req` is a different thing:
it adds a configured instance of an already installed face (ClockDataJsonMessenger.java:767-777).

### Per model

Same messages, fields and file transfer in all five plugins: Watch3 (gearn), Active2 (gearr),
Watch Active (gearp), Galaxy Watch (gearg), Gear S2/S3/Sport (gearo; its PMJSONSender is in
`pm/core/`). Only phone-side bookkeeping differs. Packages differ per Tizen version (§3).

## 2. What the phone checks

Samsung checks nothing but that the file exists (R PMInstallRequestManager.installWGT
:1188-1290): the watch verifies the package. Watch Bridge additionally reads the package
before sending (`TizenPackage`), to tell the user what it is and how likely it is to install:
kind and package id (`tizen-manifest.xml` / `config.xml`), watch face or app
(`<watch-application>` / the `wearable_clock` category), the Tizen version it needs (compared
with the watch's), and its distributor signature.

## 3. Will the watch accept it? (signatures)

Every package has an author signature and a distributor signature (`signature1.xml`); the
watch checks the distributor certificate chain against its trust store.

| distributor certificate | result | `TizenPackage.Signature` |
|---|---|---|
| Galaxy Store / Samsung production: `GEAR2 PROD Public/Partner/Platform`, `Samsung Tizen Partner`, `TIZEN STORE …` | installs on any watch [S5] | `STORE` |
| `Samsung Tizen DEVELOPER Public` with device ids (DUIDs) | only on the listed watches [S1][S2] | `DEVICES` |
| Tizen Studio's default distributor; `VD DEVELOPER Public` (what Samsung's certificate service has issued since 2025) | refused: `Check certificate error [-12]`, `Non trusted certificate <-32>` [S3][S4] | `REFUSED` |
| none | refused | `UNSIGNED` |

Certificate dates don't matter: `TizenPackage` ignores them, and so does the watch. A Galaxy
Watch3 installed a face whose `GEAR2 PROD Public Signer Class` certificate expired in December
2020 (author certificate expired 2017; FINDINGS §71).

**What the watch's installer checks** (answered 2026-12-14 from the Watch3 firmware R850XXU1DWK2:
`w-manager-service`, Tizen `app-installers` 1.31.5 and `cert-svc` 2.2.2 with Samsung's validator plugin and
`usr/share/ca-certificates/fingerprint/fingerprint_list{,_ext}.xml`). VERIFIED in watch code and files:
* The host manager does no signature check itself: it hands the file to `package_manager_request_install`
  (pkgmgr → `tpk-backend` / `wgt-backend`).
* An author signature and a distributor signature are both required ("Author or distribuor signature is
  missing"); an update must have the same author certificate as the installed package.
* The distributor chain's root decides the domain. `tizen-store`: only `GEAR2 PROD Public/Partner/Platform
  Root Class`. `tizen-test` (developer): `Samsung Tizen DEVELOPER Public/Partner/Platform` and the gear test
  roots. **`tizen-revoked`**: the Tizen Studio roots (`tizen-distributor-root-ca-*`, `tizen-developers-root`,
  `tizen-developer-root-ca`, `tizen-*-class-developer-root`), which explains `REFUSED`. The public, partner
  and platform domains (`Samsung Tizen Public/Partner/Platform Root Class`, `GEAR2 PROD`, the
  `Tizen Store` roots) set the package's privilege level.
* Device ids (DUIDs) are checked only for a `tizen-test` (developer) distributor in `signature1.xml`
  (`PluginDeviceRegistration::handleDeviceRegistration`): the watch's DUID must be listed. Store and
  partner chains skip it.
* Privilege level: the level from the distributor's domain (public < partner < platform) must cover
  every privilege in the manifest (`StepPrivilegeCompatibility`, `privilege_manager_verify_privilege`);
  a public-signed package asking for a partner privilege fails (from the installer's strings and
  Tizen's open-source `app-installers`; not decompiled).
* The sideloading rule ("Do not allow side-loading" for store-signed packages) only applies when a
  `pkgmgr/side_loading` flag file exists. It is not in the firmware image (INFERRED off; a store face
  installed, FINDINGS §71).
* A `.zip` is treated as a store download: the watch unzips it, takes `signature.zip` from it and
  replaces `signature1.xml` in the package before installing (`_wms_event_handler_convert_signature`).

Samsung's certificate service no longer issues certificates the watches accept [S4][S6], so
self-made faces can't be signed for a watch any more. Packages from the store keep their
store signature, and archives of them exist [S5][S12].

Package formats: Tizen 4.0+ watches (Galaxy Watch and later) need packages built for them,
older ones (Gear S3, S2) their own; designers published `_TW4`/`_TW3` variants [S7][S11].
`TizenPackage` warns when the watch's Tizen version is older than the package needs.

## 4. Unknowns (need a real watch)

Seen on a Galaxy Watch3 (2026-12-10, `from_where` 1, file named `tizenapp_<time>_<name>.wgt`):
`mgr_wapps_install_data_req` came 0.3 s after the request with `reason` 0 and the request id in
`result`; the SAFT send for `/system/hostmanager` was taken at once; `mgr_wapps_install_res`
(`returncode` 1) followed about 9 s later, then `mgr_clocks_order_res` with the new face first
and `mgr_apps_order_res`. The watch shows nothing while installing. Still open:

Answered 2026-12-14 from the Watch3 firmware R850XXU1DWK2 (`w-manager-service`,
`handle_mgr_wapps_install_req`, `onFTSendFile`, `wms_event_handler_install`), VERIFIED in watch code:

1. **By the basename of `filePath`.** The request stores the basename as an "Install" entry; an
   incoming SAFT file whose sender-side basename has no entry (or no extension) is rejected
   ("file send request is not found"). The `tizenapp_` prefix is not checked.
2. The request is refused before `mgr_wapps_install_data_req` if `appData`, `from_where` or
   `filePath` is missing or empty (`appData` may be the string `"null"`); the refusal is a
   `mgr_wapps_install_res`, not a `reason`. The handler always sends `reason` 0; other values not seen.
3. `from_where` must be present; it is echoed in the result, not otherwise used (INFERRED: no other read found).
4. Failure: `returncode` 2 with `errorcode` 7001 (the install failed, signature refusals included:
   pkgmgr's reason isn't passed on), 7003 (a field missing in the request), 7006 (blocked by device
   policy, MDM). The failure also carries `logdata`. Success is `returncode` 1.
5. `.tpk` and `.wgt` take the same path (pkgmgr picks the backend); a `.zip` gets its signature
   replaced first (§3). Time limits between the steps: still open.
6. The SAFT `accId`/agent-id formats for the host-manager peer (SAFT-WIRE §6).

A Watch report with a frame recording of an install (record frames in Developer options) settles most of these.

## Sources

- [S1] https://developer.samsung.com/galaxy-watch-tizen/getting-certificates/overview.html
- [S2] https://developer.samsung.com/tizen/Galaxy-Watch/certificate/creating-certificate.html
- [S3] https://developer.samsung.com/galaxy-watch-tizen/faq.html
- [S4] https://github.com/DevAaronJeong/galaxy-watch-tizen-watchface-2026 (trust store of an SM-R805N, Tizen 5.5)
- [S5] https://github.com/Tizen-Archive/tizen-archive-android (signature classification; installs via Galaxy Wearable)
- [S6] https://shad0w82.github.io/Tizen_Watch_App_DB/
- [S7] https://developer.samsung.com/galaxy-watch-tizen/studio/faq.html
- [S11] https://developer.samsung.com/galaxy-watch-tizen/studio/tutorial/compatibility.html
- [S12] https://xdaforums.com/t/tool-catalog-tizen-archive-searchable-catalog-of-tizen-watch-apps-with-signature-analysis-android-installer-no-pc-no-certificates.4805783/
- Store shutdown dates: https://www.androidauthority.com/samsung-tizen-smartwatches-galaxy-store-termination-schedule-3447771/
