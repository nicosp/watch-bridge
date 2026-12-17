# Getting Samsung's security library

**Most people don't need this.** Galaxy watches check the phone with Samsung's
security protocol (WSM) before they connect, and Watch Bridge speaks it itself
for watches that use WSM v2 (SAP version 773 or later): a real Galaxy Watch3
logged in that way, very likely every watch on Tizen 5.5 does too, and so does the
Gear S3's last firmware. The Gear S2's launch firmware uses WSM v1; its later
firmware and the Gear Sport's aren't known yet ([Which watches need it](#which-watches-need-it)). Samsung's own library,
`libwsm2.so`, is needed only for older watches that use WSM v1 (the app asks for
it when one connects), or if you turn off **Use the open-source WSM** in
Developer options. It is then used for that one step only.

We can't include it in Watch Bridge, so you add it once from **Samsung Accessory
Service**, a free Samsung app. Watch Bridge's own code handles everything else,
including the small bridge between the app and the library
([`app/wsm-jni/wsm_jni.c`](../app/wsm-jni/wsm_jni.c)).

The library has no network, file or Android access. [SAMSUNG-BLOB.md](SAMSUNG-BLOB.md)
shows the audit, and Watch Bridge accepts only that audited build:

| File | SHA-256 |
|---|---|
| `libwsm2.so` | `1d4516ff414e9d078098668d52123c544974d7fc57349a83648d2c64adc27cd8` |

It ships in Samsung Accessory Service **3.1.96.61123** and **3.1.96.41110** (arm64).

## Option 1: on the phone (easiest)

1. Install **Samsung Accessory Service** from Google Play
   (`com.samsung.accessory`). It installs on non-Samsung phones too.
2. In Watch Bridge, open **Samsung's security library** (**Add the library** on the
   status card when a watch asks for it, or Developer options) and tap **Use Samsung Accessory Service on this phone**.
3. Once it says **Added**, you can uninstall Samsung Accessory Service again.

If Google Play gives you a newer version whose library is a different build,
Watch Bridge refuses it and shows its hash. Use option 2 with one of the versions
above, and please open an issue with the hash so the new build can be audited.

## Option 2: from an APK file

If you have Samsung Accessory Service as an APK (or an `.apks` / `.xapk` / `.apkm`
bundle), copy it to the phone, then in Watch Bridge tap **Choose libwsm2.so or an
APK file…** and pick it. Watch Bridge takes only `libwsm2.so` from it.

## Option 3: just the file, extracted on a computer

From an APK on your computer:

```sh
unzip -j com.samsung.accessory.apk lib/arm64-v8a/libwsm2.so
sha256sum libwsm2.so      # must match the table above
```

From a phone that has Samsung Accessory Service installed, with `adb`:

```sh
adb shell pm path com.samsung.accessory
#   package:/data/app/~~.../base.apk
#   package:/data/app/~~.../split_config.arm64_v8a.apk   (on some installs)
adb pull /data/app/~~.../base.apk accessory.apk   # or the split_config.arm64_v8a.apk, if listed
unzip -j accessory.apk lib/arm64-v8a/libwsm2.so
```

Copy `libwsm2.so` to the phone (for example to Downloads), then in Watch Bridge
tap **Choose libwsm2.so or an APK file…** and pick it.

## Removing it

**Remove it** on the same screen deletes the copy. A watch that is connected
keeps working until it disconnects: the library only ever runs in a separate,
isolated process that exists while a watch is connected.

After that, a watch that uses WSM v1 can't connect until you add the library
again. A watch that uses WSM v2 logs in with the open-source WSM, as long as its
switch is on (the default): every connection is a fresh login, so nothing has to
be paired again.

## Which watches need it

Galaxy watches check the phone with Samsung's security protocol (WSM) before
they connect. Watch Bridge has its own open-source implementation of WSM
protocol v2 (`JavaWsmCrypto`, reconstructed in
[re/WSM-PROTOCOL.md](re/WSM-PROTOCOL.md) and tested against Samsung's library),
and uses it by default. Watches that speak v2 (SAP version 773 or later) need
no Samsung code at all. A real Galaxy Watch3 (SM-R850) logged in with it and
worked normally (FINDINGS §71). Every connection is a fresh login, as with
Samsung's own phone app.

Samsung's library, `libwsm2.so`, is needed only:

- for older watches that speak WSM v1 (below SAP version 773, SAP 3.5: the same
  cut-off as Samsung's own phone app). v1 depends on a secret table inside
  Samsung's library, which we haven't extracted and won't publish. The app asks
  for the library when such a watch connects.
- if you turn off **Use the open-source WSM** in Developer options, to use
  Samsung's implementation instead. The switch applies from the next connection.

The SAP version comes with the watch's firmware, not its model, and Samsung
doesn't publish it. These are the firmwares we have read it from (FINDINGS §65).
The Tizen version is the one each firmware reports (`platform.version`):

| Tizen | Firmware | Watch | SAP version | WSM | Samsung's library |
|---|---|---|---|---|---|
| 2.2.1 | R750XXU1ANJ4 (2014) | Gear S (SM-R750, not supported) | 518 | v1 | Needed |
| 2.3.1 | R720XXU2AOJ3 (2015, launch) | Gear S2 sport (SM-R720) | 770 (SAP 3.2) | v1 | Needed |
| 4.0.0.7 | R760XXU2FTD4 (2020, last) | Gear S3 frontier (SM-R760) | 1025 (SAP 4.1) | v2 | Not needed |
| 5.5.0.2 | R850XXU1DWK2 (2023) | Galaxy Watch3 (SM-R850) | 1025 (SAP 4.1) | v2 | Not needed |

Not yet read: the Gear S2's later firmware (up to Tizen 2.3.2, 2017), the
Gear Sport (last Tizen 4.0) and the other Tizen 5.5 watches (Galaxy Watch,
Watch Active, Active2). Going by the table, the Tizen 4.0 and 5.5 ones very
likely speak 4.1 as well.

The APKs on the [Releases](https://github.com/nicosp/watch-bridge/releases) page
contain no Samsung code: our open-source bridge (`app/wsm-jni/wsm_jni.c`) is
built in, so the one file, `libwsm2.so`, is all you add, and only in the cases
above.

There are two ways to give Watch Bridge Samsung's library:

- **Add it in the app** (any build; options 1 to 3 above): open **Samsung's security library** (**Add
  the library** on the status card when a watch asks for it, or Developer options) and tap **Use Samsung Accessory Service
  on this phone**, or choose its APK or an APK bundle (`.apks`, `.xapk`,
  `.apkm`), or `libwsm2.so` itself. The app copies only `libwsm2.so` into its
  own storage, and accepts only the audited build (the hashes in `env.sh`). You
  can uninstall Samsung Accessory Service afterwards.
- **Bundle it at build time**, for your own APK only: [DEVELOPMENT.md](DEVELOPMENT.md#bundling-samsungs-libraries-in-your-own-build).

An APK built without it (`WSM_LIBS=none`, see [DEVELOPMENT.md](DEVELOPMENT.md#building)) contains no
Samsung code and can be shared.

When it is used, Samsung's library runs only in a separate **isolated process**
(`app/.../secure/WsmService`, `android:isolatedProcess`). That process has no
permissions and can't reach Watch Bridge's files, contacts, notifications or
the network. It exists only while a watch is connected, so the library is
unloaded whenever no watch is connected, and a crash there doesn't take Watch
Bridge down. The app hands it the added `libwsm2.so` as an open file, because
the isolated process can't open the app's files.
