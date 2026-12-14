# Watch faces: list, switch, reorder, remove

The **Watch faces** screen lists the faces installed on the watch and shows one when tapped.
Its ⋮ button, touch and hold, or TalkBack's actions move a face up or down in the watch's list or,
for a face the user installed, remove it. Without a connection the screen shows the last list
the watch sent (`app/.../FaceCache.java`, in the app's files), read-only.
Code: `WatchFaces.java` (the state and parsing), `HostManagerSession` (the messages),
`app/.../WatchFacesActivity.java`. Installing faces is separate and experimental:
`../packages/INSTALL.md`. Status: matches the Watch3 plugin and the simulated watch. On a real
Galaxy Watch3: listing, switching, reordering and "Edit on phone" work, and so does installing a
face from a file; removing not tried.

**Edit on phone.** Touch and hold the watch face, swipe left to the end of the list and tap
**Edit on phone**: the watch's home screen (`com.samsung.w-home`) sends
`mgr_app_message_delivery_req` with `data` = `{"msgId":"mgr_launch_watchface_req"}`
(`mgr_launch_watchface_s_req` from the watch's settings). Samsung wakes the phone, opens its
watch faces tab and answers `mgr_host_message_delivery_req` with `data` =
`{"msgId":"mgr_launch_watchface_res","result":"success"}`, no `to`
(`watchface/messenger/ClockDataJsonMessenger.java` `launchWatchFaceTab`,
`sendResposneonLaunchingWatchFaceTab`). Watch Bridge opens its Watch faces screen and answers the
same. The answer matters: until it comes, the watch's list logs "already sent request. waiting
for response." and ignores the button; a restart of the watch clears that.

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

The phone keeps the last list, order and icons (`FaceCache`). Opening the faces screen shows them at
once and asks only for the list and order. The icons, the bulk of the traffic, are asked for again only
when the watch lists an image the saved list didn't have (a new face) or nothing is saved; "Refresh from
the watch" always asks for everything. The Watch3 sends no icon for some third-party faces (seen: a
Mr.Time face), so a face without an icon is not a reason to ask again.
| reordering | P→W `mgr_clocks_order_res {deviceid, data}`: the phone's order file, unasked (ClockDataJsonMessenger.sendClockOrderXml :849; written by DataFileManager.writeWatchFaceOrderListXML :357) | `<Order><TotalCount/><Items/><HiddenItems/></Order>` |
| removing | P→W `mgr_wapps_uninstall_req {deviceid, packageName, companion_packageName:"null"}` (PMJSONSender.java:405) → W→P `mgr_wapps_uninstall_res {result: the package or "failure", reason, errorcode}`; removed when reason is 1 or 3, or errorcode 3 (PMJSONReceiver.HandleWappsUninstallResultResponse) | then the phone asks for the list again |

**clocklist** (watchface/model/parcer/DataParser.java:269-321): one `<item>` per face with
`AppName`, `PackageName`, `ClassName`, `ImageFileName` (the icon's name in the image arrays),
`SettingFileName`, `PreLoad`, `AppCategory`, `ClockType`, optionally `Version`, `supportAOD`,
`PushPrivilege`. **Order** (ClockListOrderParser.java:67-85): `<Items>` of `<PackageName>`,
optionally `<HiddenItems>` (hidden faces aren't listed).

**Removing is limited** to faces the watch lists as not preinstalled (`PreLoad` false) and not
showing, after the user confirms. `mgr_wapps_uninstall_req` stays in `HostManagerSession.FORBIDDEN`;
`removeFace` releases it once for that one request (the same one-shot release as the new-watch
setup's EULA message). Samsung's `mgr_watchface_uninstall_req` is only for its own preloaded
"pre-watchface" instances (ClockDataJsonMessenger.uninstallWatchFace :917) and isn't used.

Not implemented: customising faces (`mgr_watchface_stylize_*`, `_modify_req`, complications),
photo faces (`mgr_watch_gallery_*`), hiding and unhiding faces.

Unknowns: whether the watch also sends `mgr_clocks_list_req` after a removal; the root element and exact text of a real clocklist; whether `mgr_clock_set_idle_res`
also arrives when the face is changed on the watch; how large `mgr_apps_icon_res` gets.
