# Getting Samsung's security library

**Most people don't need this.** Galaxy watches check the phone with Samsung's
security protocol (WSM) before they connect, and Watch Bridge speaks it itself
for watches that use WSM v2 (SAP version 773 or later): a real Galaxy Watch3
logged in that way, very likely every watch on Tizen 5.5 does too, and so does the
Gear S3's last firmware. The Gear S2's launch firmware uses WSM v1; its later
firmware and the Gear Sport's aren't known yet (README, "Samsung libraries"). Samsung's own library,
`libwsm2.so`, is needed only for older watches that use WSM v1 (the app asks for
it when one connects), or if you turn off **Use the open-source WSM** in
Developer options. It is then used for that one step only.

We can't include it in Watch Bridge, so you add it once from **Samsung Accessory
Service**, a free Samsung app. Watch Bridge's own code handles everything else,
including the small bridge between the app and the library
([`app/wsm-jni/wsm_jni.c`](app/wsm-jni/wsm_jni.c)).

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
