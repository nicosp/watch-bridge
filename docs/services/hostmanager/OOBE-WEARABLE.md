# Galaxy Wearable: how it sets up a brand-new Galaxy Watch3 (Tizen)

Scope: the **Galaxy Wearable** app (`com.samsung.android.app.watchmanager`, 2.2.72.26092361,
compileSdk 37) on a **non-Samsung** phone. This covers discovery, bonding, plugin selection and
installation, every network call on the new-device path, and the hand-off to the Watch3 plugin
(`com.samsung.android.gearnplugin`). What the plugin then says to the watch over host manager
(the OOBE messages) is covered separately in `OOBE.md` and `HOSTMANAGER.md`.

Method: static reading of the jadx output. There was no live capture, so nothing here has been
checked on a real watch.

## Verdict (short)

**Nothing in Galaxy Wearable's own path makes setting up a brand-new watch impossible offline.**
There is one condition: the plugin APK (`com.samsung.android.gearnplugin`) **and** the Accessory
Service APK (`com.samsung.accessory`) must already be installed (sideloaded).

* Every server call on the path is in one of three groups:
  1. It is skipped when there is no data network.
  2. It has a time limit (about 10 s) and a failure is treated as "no update".
  3. It is fire-and-forget background work.
* The one hard dependency is downloading a missing plugin or Accessory Service from the Play Store
  or Galaxy Store. That path blocks.
* Galaxy Wearable itself sends **no bytes to the watch**. It does three things: BLE/classic
  discovery, `createBond`, and launching the plugin with an Intent.
* Anything that could block setup sits after the hand-off, in the plugin's OOBE fragments (T&C,
  Samsung account or Reactivation Lock) and in the watch firmware. See `OOBE.md`.

## Citation conventions

* `GW:` = `$RE/re/wm-src/sources/`
* `PL:` = `$RE/re/plugin-src/sources/`
* `UW` = `com/samsung/android/app/watchmanager/` and `UT` = `com/samsung/android/app/twatchmanager/`
  (both under `GW:`)
* The decompiler renamed things. `b7.l` holds the device-rule table and `b7.k` is the rule type.
  `b7.i` is the device-type enum: `TIZEN_WATCH` is ordinal 6 (`GW:b7/i.java:61-62`).
* Each claim is marked as follows:
  * **VERIFIED**: read directly in the code.
  * **INFERRED**: a reasoned reading that the code does not fully prove.
  * **UNKNOWN**: needs a capture or the firmware.
* The `isSamsungDevice()` branches matter. Watch Bridge runs on a non-Samsung phone, so the
  non-Samsung branch is the one described, and the Samsung branch is noted only where it differs.

---

## 0. The whole flow at a glance (non-Samsung phone, new watch)

```
SetupWizardWelcomeActivity.onCreate
  ├─ checkExitCasesAndLaunchDialog (custom binary / max power saving / parental care)  [local]
  ├─ startNetworkCheck → NetworkUsageManager (dialog only on Samsung CHINA models)     [UI]
  │     └─ onContinue: initAsyncWithNetwork (name list, SCSP config, bg update sched)  [async net]
  │                    startCheckSwitching → checkPurpose → checkPermissions
  └─ startLaunchProcess → … → startInitialUpdateCheck                                 [net, skippable]
        └─ onUpdateProcessFinished(false) → WelcomeFragment
WelcomeFragment "Start" → runtime permissions → DeviceListFragment                     [UI + perms]
DeviceListFragment: BLE scan 30 s (Samsung company-ID filter) → classic inquiry       [BT]
  tap device → WearableDeviceController.processPairing → PairingFragment
PairingFragment: problemCheckBeforePairing → createBond(TRANSPORT_BREDR)              [BT]
  system SSP dialog (GW does not intercept on non-Samsung) → BOND_BONDED → wait UUIDs
  → problemCheckAfterPairing → HMConnectFragment
HMConnectFragment: resolve packages {gearnplugin, com.samsung.accessory}
  ├─ all installed → no network needed
  │     ConnectionCoordinator (plugin enable/disable, local) → ProviderInstaller
  │     (installs newer SAccessoryService from the plugin's assets, local)
  │     → PluginLauncher → startActivity(Intent "com.samsung.uhm.action.STEALTH_MODE",
  │                                       package=com.samsung.android.gearnplugin, extras…)
  └─ something missing → needs data network → Play Store page / Galaxy Store download
Plugin HMLaunchActivity → SetupWizardConnectFragment → OOBE (see OOBE.md)
```

---

## 1. Discovery and pairing

### 1.1 Scan mode: BLE first, then classic. **VERIFIED**

On a non-Samsung phone, the device list uses BLE scanning, not Samsung's SEP classic API:

```java
deviceListFragment.scannerMode = FeatureUtil.supportSem() ? ScannerMode.DEVICE_LIST_ALL : ScannerMode.DEVICE_LIST_DEVICE_ID;
```
`GW:UW/setupwizard/searching/DeviceListFragment.java:292`

* `DEVICE_LIST_DEVICE_ID` gives a `BluetoothLEScanner` (`GW:UT/connectionmanager/manager/DiscoveryManager.java:229-235`).
* The scan stops after the default 30 s (`DiscoveryManager.java:45,261`).
* When the BLE scan finishes, the list switches to `DISCOVERY_FOR_ICONX`, which is a classic
  `BluetoothAdapter.startDiscovery()` (`GW:UW/setupwizard/searching/DeviceListFragment$doDiscoveryAfterGranted$discoveryCallback$1.java:68-78`).

The SEP path (`DEVICE_LIST_ALL`) reads the classic EIR manufacturer data through
`semGetManufacturerData()`. The non-SEP stub returns null:

```java
public byte[] getManufacturerData(BluetoothDevice bluetoothDevice) {
    Log.i(TAG, "[SDL_BT]Unused API");
    return null;
```
`GW:UW/sdllibrary/BluetoothDeviceManager.java:25-27`

So on a non-Samsung phone, a Watch3 is recognised in one of two ways:

1. from its **BLE advertisement**, or
2. from its **classic inquiry name** alone (§1.3).

### 1.2 BLE scan filter and the manufacturer-data format. **VERIFIED** (code), **UNKNOWN** (real Watch3 bytes)

The scan filter is Samsung's company ID, in both byte orders, with low-latency scanning:

```java
int[] iArr = {117, 29952};          // 0x0075 and 0x7500
...
arrayList.add(new ScanFilter.Builder().setManufacturerData(iArr[i2], bArr, bArr2).build());
...
builder.setScanMode(2);             // SCAN_MODE_LOW_LATENCY
```
`GW:UT/connectionmanager/scanner/BluetoothLEScanner.java:28-45`

The raw scan record is reduced to the bytes after `FF 75 00`
(`GW:UT/connectionmanager/util/ManufacturerUtil.java:43-82`). A fake AD header
`[len, 0xFF, 0x75, 0x00]` is then put in front of those bytes
(`ManufacturerUtil.java:17-31`).

The code first tries the newer Samsung "SS" format, `SamsungMFFormat`, which Buds and Wear OS
use. If that is not a watch-type SS record, it falls back to the Tizen-era `WatchMFFormat`
(`GW:UT/connectionmanager/manager/DeviceManager.java:291-303`). `WatchMFFormat` reads these offsets
of the header-prefixed array:

| byte | meaning | code |
|---|---|---|
| 4 | format version, must be `1` | `if (bArr[4] == 1)` |
| 5,6 | `00`, serviceId | `if (bArr[5] == 0) this.mServiceId = bArr[6];` |
| 7,8 | `00`, pluginId | `if (bArr[7] == 0) this.mPluginId = bArr[8];` |
| — | "plugin device" = serviceId 2 and pluginId 1 | `if (this.mServiceId == 2 && this.mPluginId == 1) this.mIsPluginDevice = true;` |
| 9 | **purpose**: 1 = SETUP_MODE, 2/3 = auto-connection, 4 = wearing, 5 = switching | `this.mPurpose = bArr[9];` |
| 10 | type: bit 1 = supports HFP; `0xFF` means a device ID follows | `this.mType = bArr[10];` |
| 13,14 | device ID (only if type == 0xFF) | `System.arraycopy(bArr, 13, bArr2, 0, 2);` |
| 15/16 | device category / OS version | — |

`GW:UT/connectionmanager/util/WatchMFFormat.java:41-92`, `isSetupMode()` at `:134-136`:
```java
return this.mIsPluginDevice && this.mPurpose == 1;
```

**UNKNOWN:** the exact bytes a Watch3 sends in pairing mode. In particular, we do not know
whether its advertisement parses as an SS watch record or as `WatchMFFormat`. A capture would settle it.

### 1.3 How "Galaxy Watch3" is recognised: by name. **VERIFIED**

The device type and plugin are chosen **by the Bluetooth name**, not by a manufacturer device ID.
`WearableDevice.updateCategoryName()` works as follows:

1. If the 2-byte device ID is non-zero, it looks the ID up in the server-refreshed
   `support_devices_info` prefs, falling back to the bundled map `b7.d`. That map holds only
   Wear OS IDs.
2. Otherwise it strips the bracket suffix from the name.

```java
String removeBraceString = removeBraceString(this.name);   // "Galaxy Watch3 (A1B2)" -> "Galaxy Watch3"
this.category = removeBraceString;
```
`GW:UT/connectionmanager/define/WearableDevice.java:72-99`

Then the rule is looked up: `this.rule = b7.l.b(this.category);` (`WearableDevice.java:461`).
The rule table is **hard-coded in the APK**:

```java
k kVar9 = new k("com.samsung.android.gearnplugin", "Galaxy Watch3 Plugin", "Galaxy Watch3", "93", null, iVar2, false, 0, 0, 0, 0, R.drawable.scanning_list_watch, R.drawable.ic_watch, false, 0, null, 0L, 0, 33456036);
hashMap2.put("Galaxy Watch 3", kVar9);
hashMap2.put("Galaxy Watch3", kVar9);
```
`GW:b7/l.java:86-88`

Here `iVar2` is `TIZEN_WATCH`. Decoding the default-mask `33456036` through the synthetic
constructor (`GW:b7/k.java:206-207`) gives:

* minSdk = -1, maxSdk = 1000, so there is no Android-version block on API 37;
* `supportNonSamsung` = true;
* `multiConnection` = false;
* minimum RAM = 1024 MB.

**INFERRED** (arithmetic on the mask, not run): the device is accepted on Android 17 by
`isSupportedInHostDevice` (`GW:UT/util/BluetoothApiUtil.java:415-427`) and by
`problemCheckBeforePairing` (`GW:UW/setupwizard/pairing/PairingProblemChecker.java:192-205`).

The classic-inquiry fallback needs **only the name**. It builds the device with
`isSetupMode = true` by default:

```java
notifyDeviceFound(new WearableDevice(bluetoothDevice.getName(), bluetoothDevice.getAddress(), bluetoothDevice.getBluetoothClass()));
```
`DiscoveryManager.java:365-373`

The default comes from `(i2 & 8) != 0 ? true : z9` in `WearableDevice.java:566`.

### 1.4 Converting an LE address to a BR/EDR address. **VERIFIED** (code), **UNKNOWN** (whether the Watch3 needs it)

For a Tizen watch found over BLE, the code branches on the device type:

```java
if (bluetoothDevice2.getType() != 2) {      // not LE-only → use as is
    b.i(TAG, "getWearableDeviceFromWatchFormat", "classic Tizen");
    return new WearableDevice(bluetoothDevice2, watchMFFormat.isSetupMode(), watchMFFormat.getDeviceId());
}
BluetoothDevice bRDevice = DeviceUtil.getBRDevice(bluetoothDevice2);   // LE → BR conversion
```
`DeviceManager.java:235-260`

The conversion (`GW:UT/connectionmanager/util/WatchMFConverter.java:94-140,151-183`) does this:

* It rotates bytes 1–5 of the LE address right by one bit:
  `((b8 & 1) << 7) | ((b8 & 254) >> 1)`.
* It replaces the first hex digit with the character right after `(` in the LE name.

This is the inverse of `convertBREDRtoLE`, which sets `|0xC0` on byte 0 and rotates bytes 1–5
left by one bit (`:41-75`). The BR name is the LE name with the last 3 characters dropped.
The check for that is `str.contains(") LE")` at `GW:UT/connectionmanager/util/DeviceUtil.java:49`.

**INFERRED:** the LE advertisement name looks like `"Galaxy Watch3 (XXXX) LE"`.
**UNKNOWN:** whether a Watch3 in pairing mode needs this conversion at all, i.e. whether it
shows up as dual-mode or as LE-only, and whether its LE address really follows this scheme.

### 1.5 No GATT, SAP, OOB or "connection request" step before bonding. **VERIFIED**

`PairingFragment.startCreateBond()` uses the SAK/GAK verification only for Wear OS devices.
For any other device it calls `createBond` directly:

```java
if (wearableDevice != null && wearableDevice.isWearOSDevice()) { ... verificationManager.requestSAKVerify(bluetoothDevice); return; }
z6.b.k(TAG, "startCreateBond", "createBond call");
DevicePairingManager devicePairingManager2 = new DevicePairingManager();
...
if (devicePairingManager2.requestPairing(this.currentDevice)) { return; }
this.terminatePairingHandler.postDelayed(this.terminatePairingRunnable, 10000L);
```
`GW:UW/setupwizard/pairing/PairingFragment.java:1156-1195`

Grepping the whole GW tree for `createBondOutOfBand`, `OobData` and `setPin(` finds nothing.
The only `connectGatt` and RFCOMM-socket users are:

* `connectionmanager/service/BluetoothLeService` (Ring/band);
* `sak/BluetoothSecureManager` and `sak/BluetoothInsecureManager` (Wear OS SAK).

The GATT-based "watch transfer" (`WatchSwitchUseCase`) is for Wear OS too.

### 1.6 Bonding call. **VERIFIED**

```java
if (PlatformUtils.isSamsungDevice() && z9) { return BluetoothDeviceFactory.get().createBond(bluetoothDevice); } // semCreateBond((byte)1)
if (PlatformUtils.isSamsungDevice() || !z9 || Build.VERSION.SDK_INT < 37) { return bluetoothDevice.createBond(); }
b.i(TAG, "createBond", "createBond call with BluetoothDevice.TRANSPORT_BREDR");
bluetoothDevice.createBond(1);
return false;
```
`GW:UT/manager/DevicePairingManager.java:42-52`

* `z9` comes from `useSemCreateBondDevice()`, which is true for `TIZEN_WATCH`
  (`WearableDevice.java:466-472`).
* So on Android 17 (API 37), on a non-Samsung phone, GW calls **`createBond(TRANSPORT_BREDR)`**.
  Bonding is over classic Bluetooth, which matches SAP over RFCOMM.
* The call returns `false`, so the **10 s terminate timer** is armed (`PairingFragment.java:1194`).
  The timer is removed when `PAIRING_REQUEST` arrives (`:174-176`). If it fires, `doCancel()`
  calls `removeBond` on non-Samsung phones (`:762-769`).
* Discovery is cancelled first if it is still running (`DevicePairingManager.java:70-73`).

### 1.7 Passkey and numeric comparison. **VERIFIED**

GW listens for `PAIRING_REQUEST`, `BOND_STATE_CHANGED` and `ACTION_UUID`
(`PairingFragment.java:132-136`). It steps into the pairing request **only on Samsung phones**:

```java
int intExtra = intent.getIntExtra("android.bluetooth.device.extra.PAIRING_VARIANT", -1);
if (PlatformUtils.isSamsungDevice()) {
    if (intExtra == 2) { handlePasskeyConfirmation(intent, device); }   // shows own passkey UI, abortBroadcast()
    else if (isRingSkipUserConfirmation) { handleJustWoksConfirmation(device); }
}
```
`PairingFragment.java:182-189`

Variant 2 is `PAIRING_VARIANT_PASSKEY_CONFIRMATION`, i.e. SSP numeric comparison.

**On a non-Samsung phone, Android's own pairing dialog handles the confirmation.** GW's in-app
OK button calls `setPairingConfirmation(true)` (`:543-558`, and `BluetoothApiUtil.java:339-345`).
That path is reached only through its own passkey UI, which on non-Samsung phones is not shown
because the broadcast is never aborted.

**INFERRED:** the Watch3 uses SSP numeric comparison, and the user confirms on both screens.
That fits variant 2 being the only case handled for watches.

### 1.8 After bonding. **VERIFIED**

* `BOND_BONDED` (12): if UUIDs are present, GW calls `handleAfterPaired`. Otherwise it waits for
  `ACTION_UUID`, or for **3 s**, and then goes on anyway
  (`PairingFragment.java:155-165, 738-747`).
* `BOND_NONE`: the device-list screen comes back (`:155-158`).
* LE-link bond events are ignored: `com.samsung.bluetooth.device.extra.LINKTYPE == 2`, `:150-153`.
  This is a Samsung-only extra.
* `problemCheckAfterPairing` only flags Wear OS region problems and fake Buds
  (`PairingProblemChecker.java:174-190`). For a Tizen watch it returns `NO_PROBLEM`.
* `handlePairingSuccess` then branches:
  * Non-Samsung phone, plugin **not** installed, Play Store not usable: it shows a "download
    details" screen. In this case `setPairedByTUHM(true)` is skipped.
  * Otherwise: `setPairedByTUHM(true)`, then the success animation, then `startHMConnectFragment()`
    (`PairingFragment.java:910-934, 641-661`; `PairingFragmentUIHelper.java:507-520`).

### 1.9 What makes the watch accept the phone. **UNKNOWN** (watch side), **INFERRED**

GW sends nothing to the watch before or during bonding, and it opens no sockets. A watch in
pairing mode is discoverable and connectable over classic Bluetooth and advertises over BLE.

* Bonding is a standard SSP bond that the phone starts.
* After the bond, the plugin and Accessory Service open SAP over RFCOMM and run the HM OOBE.
* Whether the watch firmware then refuses anything it doesn't like (for example an unexpected
  `hmVer` or a missing Samsung-account step) is a question for the watch side. See `OOBE.md`.

### 1.10 Another path: a watch already bonded through Android Settings. **VERIFIED**

On a non-Samsung phone, a bonded watch that isn't HM-connected triggers a 2 s LE scan for the
same address in SETUP_MODE.

* If the scan finds it, GW **removes the bond and pairs again** (`removeBond`, then wait for
  `BOND_NONE`, then `processPairing`).
* If not, GW goes straight to launching the plugin.

Sources: `GW:UW/setupwizard/searching/WearableDeviceController.java:101-149, 163-173, 254-285`.

---

### 1.11 What Watch Bridge does

`WatchDetector` decides which paired devices are a supported watch:

1. **Name**, as §1.3: the model without its bracket ending, for the Tizen models only.
2. **Manufacturer data** in the §1.2 format, on Samsung phones (`semGetManufacturerData()`, by
   reflection). Not tried on a Samsung phone.
3. **Service**: the paired device offers Samsung Accessory Service's RFCOMM service
   (`a49eb41e-cb06-495c-9f4f-bb80a90cdf00`, which it connects to: `SABtRfConnection.java:473`).
   Galaxy Wearable has no such check: by its code, on a non-Samsung phone it doesn't recognise a
   paired watch whose name was changed. Android does
   list the service among a paired Galaxy Watch3's stored UUIDs (`dumpsys bluetooth_manager`,
   2026-12-21); not tried with a watch that was actually renamed.

A device named as another Samsung model (Wear OS watch, Buds, Fit) is refused before 2 and 3. A watch
none of them recognises can be picked from all paired devices. An unpaired watch is searched for by
name only.

## 2. Plugin choice and installation

### 2.1 Device to plugin package. **VERIFIED**

The mapping is the hard-coded rule (`b7/l.java:86-88`, §1.3):
`"Galaxy Watch3" → com.samsung.android.gearnplugin`. No server is consulted for it.

The packages GW requires come from `UpdatePackageSet`:

```java
hashSet.add(this.mRegisteredPackageNameOnSamsungApps);         // the plugin
if (PlatformUtils.isSamsungDevice()) { return; }
...
if (b8 != null && ((ordinal = b8.f4140g.ordinal()) == 2 || ordinal == 4 || ordinal == 6)) {
    str2 = GlobalConst.PACKAGE_NAME_SAMSUNG_ACCESSORY;          // "com.samsung.accessory"
```
`GW:UT/update/UpdatePackageSet.java:25-44`

So on a non-Samsung phone the set is **{`com.samsung.android.gearnplugin`, `com.samsung.accessory`}**.
`PluginLauncher.verifyPackagesEnabledForLaunch` checks the same set before launching
(`GW:b7/k.java:156-160`; `GW:UW/setupwizard/launch/domain/PluginLauncher.java:158-177`).

### 2.2 Whether a download is mandatory. **VERIFIED**

Only when a package is missing:

```java
if (PlatformPackageUtils.INSTANCE.existPackage(context, (String) obj)) { arrayList.add(obj); } else { arrayList2.add(obj); }
this.toDownloadSet.addAll(arrayList2);
this.toUpdateSet.addAll(arrayList);
```
`GW:UW/setupwizard/downloadinstall/DownloadPackageResolver.java:52-73`

The network gate:

```java
if (getToDownloadSet().isEmpty() || PlatformNetworkUtils.isDataNetworkConnected(getActivity())) {
    startConnectionProcess();
} else {
    showNetworkCheckFragment();
}
```
`GW:UW/setupwizard/downloadinstall/HMConnectFragment.java:695-700`

The update check for installed packages runs only on Samsung phones:
`return isSamsungDevice && !isEmpty && z10;` (`DownloadPackageResolver.java:42-50`).

When a download is needed (`DownloadInstallCoordinator.startDownloadProcess`,
`GW:UW/setupwizard/downloadinstall/DownloadInstallCoordinator.java:197-213`):

* If `toDownloadSet` is empty, the coordinator goes to `confirmAllProviderInstallations()`.
  This is local.
* Else, if the Play Store is "available", it shows the "install from Play Store" dialog and opens
  the Play Store page. That page is the one that says "not compatible" on Android 17
  (FINDINGS §1).
* Else it downloads through the Galaxy Store stub (`vas.samsungapps.com`, §3).

"Play Store available" means all of the following
(`GW:com/samsung/android/app/global/utils/PlatformUtils.java:346-354`):

```java
return !isSamsungDevice && existPackage && equals;
```

* the phone is not a Samsung phone;
* `com.android.vending` is installed;
* GW **itself was installed by the Play Store**.

### 2.3 When the plugin is already installed. **VERIFIED**

No network is needed. `ConnectionCoordinator.startConnection()` does three things:

1. It turns Bluetooth on.
2. It runs `ConnectionTargetInfo.init()`, which only validates the address and category.
3. It runs `PluginChangeManager`, which enables the target plugin and disables other
   non-multi-connection plugins through `PackageManager` and a `Messenger` to the plugins'
   `com.samsung.android.app.watchmanager.PLUGIN_SWITCH_SERVICE`.

Sources: `ConnectionCoordinator.java:122-186, 229-231`;
`GW:UT/packagecontroller/PluginMessenger.java:39,248-262` (messages 101 = ENABLE_REQ,
102 = DISABLE_REQ, 200/201/202 = responses).

After that, `startDownloadFlow()` runs. With nothing to download it calls `ProviderInstaller`.
`ProviderInstaller` reads the plugin's `assets/PackageInstallerInfo.xml` and installs
`assets/GearModuleApks/SAccessoryService_signed.apk` **from the plugin APK**, but only if the
bundled copy is newer than the installed one. This step needs no network.

* `ProviderInstaller.java:24, 62-82, 200-246` (`GW:UT/update/`)
* `gearnplugin.apk!assets/PackageInstallerInfo.xml`:
  `<device name="Galaxy Watch3"> … <package requiredForNonSamsung="true">com.samsung.accessory</package>`

Note: `com.samsung.accessory` is **also** in `toDownloadSet` when it is missing (§2.1). The
bundled copy therefore helps only as an upgrade. A missing Accessory Service still sends GW to the
store path. **VERIFIED** (the two code paths), **INFERRED** (how they combine).

---

## 3. Every network/server call on the new-device path

| # | Call | Where | Mandatory? | Offline / server gone |
|---|---|---|---|---|
| N1 | Network-usage consent dialog | `NetworkUsageManager.java:92` `if (!isSamsungChinaModel \|\| doNotShowNetworkDialog) { continueProcess(); return; }` | Only on Samsung China models | Non-China phones never see it. **VERIFIED** |
| N2 | Device-name list refresh, every 12 h (`api.samsungcloud.com`, SCSP) | `SetupWizardWelcomeActivity$initAsyncWithNetwork$1.java:~40-95`, `GW:b7/h.java:103-106,248-251` | No (async coroutine; results go into the `support_devices_info` prefs) | The bundled map `b7.d` and the name fallback still work. A Watch3 is matched by name anyway (§1.3). **VERIFIED** (async), **INFERRED** (no UI wait) |
| N3 | SCSP configuration download (`GWConfiguration`, may override the stub URL) | `…$initAsyncWithNetwork$1.java:111-115` → `ScspHelper.downloadConfiguration` (`GW:UW/setupwizard/scsp/ScspHelper.java:48-70`, `try/catch`) | No (async) | Default stub URL `https://vas.samsungapps.com/stub/` (`GW:a7/k.java:57-66`). **VERIFIED** |
| N4 | Background update-check scheduling (WorkManager) | `…$initAsyncWithNetwork$1.java:118` | No | Scheduling only. **VERIFIED** |
| N5 | **Foreground "initial" update check** (Galaxy Store stub: GW app and plugins) | `SetupWizardWelcomeActivity.java:688-697` | Only if there is a data network **and** the last check was long enough ago | **No network:** `onUpdateProcessFinished(false)`, so the flow continues. **Network but server gone:** the timer `max(10000, n*2000)` ms fires (`UpdateManager.java:529-539`), giving `onUpdateCheckFail(UPDATE_CHECK_FAIL_BY_NETWORK)` (`:444-455`). LoadingFragment turns that into `onUpdateUnAvailable()` unless the user started from the plugin's update button (`LoadingFragment$mUpdateCallback$1.java:28-38`), then `onUpdateProcessFinished(false)`. Result: **about 10 s delay, then the flow continues.** **VERIFIED** |
| N6 | Country code (`CountryCodeGenerator`) before the stub request | `UpdateManager.java:509-519` | Only inside N5 | Covered by N5's timer. **VERIFIED** (timer started before the request at `:509`) |
| N7 | Per-device update check `checkUpdatablePackages` | `SetupWizardWelcomeActivity.java:742-757` | For a brand-new device `rule == null` at app start, so it goes to N5; with no network the flow skips it | **VERIFIED** |
| N8 | Runtime update check of installed packages at connect time | `DownloadInstallCoordinator.java:244-257` + `DownloadPackageResolver.java:42-50` | **Samsung phones only** | Never runs on a non-Samsung phone. **VERIFIED** |
| N9 | **Download of a missing plugin / Accessory Service** | `HMConnectFragment.java:695-700`, `DownloadInstallCoordinator.java:197-213` | **Yes, if missing** | No network: `NetworkConnectionFragment` blocks. Play Store route: "not compatible". Galaxy Store stub route: fails. **This is the one hard dependency.** Avoid it by sideloading both APKs. **VERIFIED** |
| N10 | Terms / EULA / privacy notice | `WelcomeFragment.java:436-456` (China-only text); `GW:UW/setupwizard/welcome/pn/PrivacyNoticeUtils.java:22-28` (`assets.open(path)`) | China only, and **bundled in APK assets** | No network. The `wearablemanager.penup.com` legal URL (`GlobalConst.java:113`) is only a "learn more" link. **VERIFIED** |
| N11 | Samsung account | `SAGUIDHelper.getGUID` only behind `!UpdateUtil.isQAStoreConfirmed()` (QA-store test mode) and a debug tap (`DeviceListFragment.java:650-660`; `LoadingFragment.java:578-586, 937-938`); `UpdateUtil.java:156-168` returns true outside QA mode | **No** | GW never asks for a Samsung account for a new watch. The plugin's OOBE may (`SetupWizardSALoginWithReactivationLockFragment`, `PL:com/samsung/android/gearoplugin/activity/HMLaunchActivity.java:268`). **VERIFIED** (GW side) |
| N12 | Country / region gate | None for a Tizen watch. `problemCheckAfterPairing` region check is Wear OS only (`PairingProblemChecker.java:179-182`) | No | **VERIFIED** |
| N13 | Device registration / activation with a server | None in GW. `updateDataBeforeLaunch` writes only GW's **local** device registry provider (`GW:UT/update/PluginActivityStarter.java:134-161`) | No | **VERIFIED** (no network calls found) |
| N14 | Analytics (`SALogUtil.insertSALog`, DiagMon, `HistoryEventLogger`) | Throughout | No: `void`, fire-and-forget; `HistoryEventLogger` is a local Room DB | **INFERRED** (nothing waits on a return value) |
| N15 | Parental-care check | `GW:UW/setupwizard/parental/ParentalRestrictionChecker.java:74-77` `if (Build.VERSION.SDK_INT < 36 \|\| !PlatformUtils.isSamsungDevice()) return true;` | No | Local content provider, Samsung only. **VERIFIED** |
| N16 | Watch firmware update check | Not in GW's new-device path. The plugin owns FOTA | — | **VERIFIED** (absent in GW), plugin side see `OOBE.md` |

The background update worker (`BackgroundUpdateCheckWorker`) and `CriticalUpdateChecker` run
outside the setup UI. **INFERRED** from their package and naming: they do not gate setup.

---

## 4. Hand-off to the plugin

### 4.1 Intent. **VERIFIED**

```java
Intent intent = new Intent(GlobalConst.ACTION_STEALTH_MODE);   // "com.samsung.uhm.action.STEALTH_MODE"
intent.setPackage(str);                                         // "com.samsung.android.gearnplugin"
```
`GW:com/samsung/android/app/global/utils/PlatformUtils.java:147-151`;
`GlobalConst.java:26`

Extras (`GW:UT/update/PluginActivityStarter.java:33-45, 88-124`):

| extra | value for a new watch from the device list |
|---|---|
| `target_page` | `""` |
| `launch_mode` (int) | `1003` = `LAUNCH_MODE_DEVICE_LIST` (set by `PairingFragment.startHMConnectFragment`, `:660`) |
| `switching` (bool) | `false` |
| `phone_switching` (bool) | `false` |
| `is_bond_loss_recovery` (bool) | `false` |
| `is_auto_switch` (bool) | `false` |
| `pairedByTUHM` (bool) | `true` if GW bonded it in this session (§1.8) |
| `device_address`, `deviceid`, `bt_addr` | the **BR/EDR MAC** |
| `device_name` | category, e.g. `"Galaxy Watch3"` |
| `updateAvailableForApps` (String[]) | updatable packages (empty offline) |
| `device_os_version` (int) | from the advertisement, usually 0 |
| `uhm_version` (int) | GW versionCode |

Flags:

* `FLAG_ACTIVITY_NEW_TASK` (268435456) is always set.
* `FLAG_ACTIVITY_CLEAR_TASK` (32768) is added for launch modes 1002, 1003, 1009 and 1011, and
  again when `pairedByTUHM` is true.

After `startActivity`, GW broadcasts
`com.samsung.android.app.watchmanager.ACTION_START_DEVICE_PLUGIN` with extra `package_name`,
guarded by the signature permission `com.samsung.android.hostmanager.permission.ACCESS_UNIFIED_HOST_MANAGER`
(`PluginActivityStarter.java:67-85`).

Before the launch, GW adds the device to its **local** registry provider
(`com.samsung.android.uhm.framework.appregistry.BaseContentProvider.provider`, declared in GW's
manifest) with package, category and address (`PluginActivityStarter.java:134-161`).

There is no AIDL call and no "isNewDevice" or OOBE flag. The plugin works out that the watch is
new on its own (next section).

### 4.2 What the plugin does with it. **VERIFIED**

`PL:com/samsung/android/gearoplugin/activity/HMLaunchActivity.java:166-221`:

```java
if (isFirstLaunch()) { this.mIntent.removeExtra("launch_mode"); this.mIntent.putExtra("launch_mode", 1010); intExtra = 1010; }
...
if (intExtra == 1003 || intExtra == 1002 || intExtra == 1005 || intExtra == 1008 || intExtra == 1010) {
    ... z = HostManagerInterface.getInstance().isConnected(this.mDeviceId);
    if (!z) {
        if ((intExtra == 1002 || intExtra == 1003) && this.mIntent.hasExtra("launch_mode") && !this.mIntent.getBooleanExtra("pairedByTUHM", true)) {
            Log.i(str, "Launched by BT settings without pairing in tUHM.");
        } else { z2 = true; }       // → SetupWizardConnectFragment (connect + OOBE)
```

If `z2` stays false, the plugin opens `MainInfoActivity` instead
(`HMLaunchActivity.java:209-214`). So a new, unconnected watch leads to `SetupWizardConnectFragment`
and then the OOBE fragments:

* `SetupWizardTncFragment`
* `SetupWizardSALoginWithReactivationLockFragment`
* `SetupWizardRestoreWatchSettingsFragment`
* and others

Source: `HMLaunchActivity.java:259-300`. The end screen is `SetupWizardCompleteActivity`
(`:365-374`).

### 4.3 What GW expects back. **VERIFIED** (no callback), **INFERRED** (state source)

GW waits for nothing. After `startActivity` it finishes its task (`checkSafeRemoveTask`, then
`RemoveTaskChecker`) (`PluginActivityStarter.java:56-65,126-131`).

* "Setup complete" is shown by the **plugin**.
* Later, GW reads connection state from its registry provider, which the plugin and HM update
  (`isConnected == 2` is used as "connected", for example `WearableDeviceController.java:166-168`).

---

## 5. What a third-party app must reimplement for a brand-new watch

Watch Bridge replaces GW, the plugin and Accessory Service. From GW's part of the job it needs:

**Must implement (protocol / BT):**

1. **Discovery.** This needs one of the following:
   * a BLE scan filtered on manufacturer ID `0x0075`, parsing purpose byte 9 == 1 (SETUP_MODE) as in §1.2;
   * a classic inquiry matching the name prefix `Galaxy Watch3` / `Galaxy Watch 3`;
   * the CDM name-pattern association already used (FINDINGS §55).
2. **The BR/EDR address.** If the watch is only seen over LE, derive the BR address as in §1.4.
   Classic inquiry avoids this.
3. **Bonding.** Call `createBond(BluetoothDevice.TRANSPORT_BREDR)`, and let Android's system SSP
   dialog do the numeric comparison. A normal app cannot call `setPairingConfirmation`; GW does not
   either on non-Samsung phones. Wait for `BOND_BONDED`, then for `ACTION_UUID` or a short timeout
   (GW uses 3 s).
4. **Then the part GW does *not* do**, which is everything the plugin does: SAP over RFCOMM, the
   WSM/auth step, and the HM OOBE conversation. See `OOBE.md`, `HOSTMANAGER.md` and FINDINGS
   §§8-45.

**Only UI / local bookkeeping in GW (not needed, or optional):**

* the welcome carousel;
* the network-usage dialog (China);
* the privacy notice (China, from bundled assets);
* the location-on prompt (only API 29-30, `WelcomeFragment.java:223-245`);
* runtime-permission screens;
* the passkey screen (Samsung only);
* the "download details" screen;
* the pairing and connect animations;
* help guides;
* plugin enable/disable (`PluginChangeManager`);
* launch history and the GW device registry;
* analytics.

**Not needed:** Samsung account, any server registration, the update check, or a store download.
In GW none of these is required for a new Tizen watch (§3).

---

## 6. UNKNOWNs

* **U-W1** The exact BLE advertisement of a Watch3 in pairing mode: whether it parses as
  `WatchMFFormat` (version 1, serviceId 2, pluginId 1, purpose 1) or as an SS-format watch record,
  and whether the device ID is present.
* **U-W2** Whether the Watch3 appears as dual-mode or LE-only to an Android 17 scan, and so whether
  the LE→BR conversion (§1.4) is ever used. Also whether its `"(XXXX)"` name suffix really holds
  the first BR hex digit, as `getBRFirstAddress` assumes.
* **U-W3** The SSP association model the Watch3 uses: numeric comparison is assumed. Also whether
  it accepts a bond started over `TRANSPORT_BREDR` from a non-Samsung stack without anything extra.
* **U-W4** Whether the watch firmware checks anything at the bond / first-SAP step that GW would
  normally have prepared. Nothing in GW suggests it does, because GW sends nothing to the watch.
  (Answered: FINDINGS §71 and §72. A real Galaxy Watch3 bonded through the companion-device dialog
  only, then set up and connected normally, from the emulator and from a Xiaomi phone. The
  watch's host manager keys its state on the `btMac` sent in the host-manager messages, not on the
  bond: HOSTMANAGER.md U5.)
* **U-W5** What happens when `createBond(1)` on API 37 reports no `PAIRING_REQUEST` within 10 s.
  GW cancels and removes the bond; a Just-Works bond with no request broadcast would be dropped.
* **U-W6** Whether the plugin's OOBE (TnC, Samsung account / Reactivation Lock, restore) can be
  skipped offline. That is the other effort's scope; see `OOBE.md`. (Answered there: Watch Bridge's
  own offline setup, without Samsung account or restore, set up a factory-reset Galaxy Watch3 with
  Reactivation Lock off; FINDINGS §71.)
* U-W1, U-W2, U-W3 and U-W5 are Bluetooth-stack questions (advertising, transport, SSP model); the
  host-manager firmware does not answer them, and bonding works in practice (FINDINGS §71, §72).
  Not checked further (2026-12-14).
* **U-W7** The exact server behaviour of N2 and N3 when the endpoints return errors instead of
  timing out. Both are wrapped in `try/catch` coroutines and are not awaited by the UI, so the
  risk is low.
