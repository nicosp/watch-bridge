# Watch faces: list and switch

The **Watch faces** screen lists the faces installed on the watch and shows one when tapped.
Code: `WatchFaces.java` (the state and parsing), `HostManagerSession` (the messages),
`app/.../WatchFacesActivity.java`. Installing faces is separate and experimental:
`../packages/INSTALL.md`. Status: matches the Watch3 plugin and the simulated watch; not yet
tried on a real watch.

Paths are under `private/re/plugin-src/sources/com/samsung/android/hostmanager/`.
All messages are plain host-manager JSON (ch 103).

| when | message | carries |
|---|---|---|
| every connection | W→P `mgr_watch_info_res` | `watchface`: the face showing now |
| full sync (sync_required 1/2) | W→P `mgr_apps_info_res` | `clocklist` (XML, below) |
| on demand | P→W `mgr_clockslist_req {deviceid}` → W→P `mgr_clockslist_res {clocklistname, clocklist}` | the list (WatchFaceModelHost.java:814; ClockDataJsonMessenger.java:318) |
| on demand | P→W `mgr_clocks_order_req` → W→P `mgr_clocks_order_res {data}` | the order (ClockListOrderParser) |
| on demand | P→W `mgr_apps_icon_req {sync:"all"}` → W→P `mgr_apps_icon_res {imagenamearray[], imagedataarray[]}` | icons, base64 (only "all" exists: JSONUtil.java:63) |
| the watch's list changed | W→P `mgr_clocks_list_req {clocklist, …, image arrays}` → P→W `mgr_clocks_list_res {result:"success", reason:0}` | the new list |
| switching | P→W `mgr_clock_set_idle_req {deviceid, pkgName}` → W→P `mgr_clock_set_idle_res {pkgName}` | ClockDataJsonMessenger.java:864, :734 |

**clocklist** (watchface/model/parcer/DataParser.java:269-321): one `<item>` per face with
`AppName`, `PackageName`, `ClassName`, `ImageFileName` (the icon's name in the image arrays),
`SettingFileName`, `PreLoad`, `AppCategory`, `ClockType`, optionally `Version`, `supportAOD`,
`PushPrivilege`. **Order** (ClockListOrderParser.java:67-85): `<Items>` of `<PackageName>`,
optionally `<HiddenItems>` (hidden faces aren't listed).

Not implemented: customising faces (`mgr_watchface_stylize_*`, `_modify_req`, complications),
photo faces (`mgr_watch_gallery_*`), uninstalling (`mgr_watchface_uninstall_req`), changing the order.

Unknowns: the root element and exact text of a real clocklist; whether `mgr_clock_set_idle_res`
also arrives when the face is changed on the watch; how large `mgr_apps_icon_res` gets.
