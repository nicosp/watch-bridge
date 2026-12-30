# Watch faces: list, switch, reorder, remove

The **Watch faces** screen lists the faces installed on the watch and shows one when tapped.
Its ⋮ button, touch and hold, or TalkBack's actions move a face up or down in the watch's list or,
for a face the user installed, remove it. Without a connection the screen shows the last list
the watch sent (`app/.../FaceCache.java`, in the app's files), read-only.
Code: `WatchFaces.java` (the state and parsing), `HostManagerSession` (the messages),
`app/.../WatchFacesActivity.java`. Installing faces is separate:
`INSTALL.md`. Status: matches the Watch3 plugin and the simulated watch. On a real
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
| on demand | P→W `mgr_apps_icon_req {sync:"all"}` → W→P `mgr_apps_icon_res {imagenamearray[], imagedataarray[]}` | the preinstalled apps' and faces' icons, base64 (only "all" exists: JSONUtil.java:63) |
| an icon is missing | P→W `mgr_get_app_icon_req {packageName, className, clock_type}` → W→P `mgr_get_app_icon_res {packageName, className, appCategory, iconData, result}` | one icon (HOSTMANAGER.md, "App details and icons") |
| the watch's list changed | W→P `mgr_clocks_list_req {clocklist, …, image arrays}` → P→W `mgr_clocks_list_res {result:"success", reason:0}` | the new list |
| switching | P→W `mgr_clock_set_idle_req {deviceid, pkgName}` → W→P `mgr_clock_set_idle_res {pkgName}` | ClockDataJsonMessenger.java:864, :734 |

The phone keeps the last list, order and icons (`FaceCache`). Opening the faces screen shows them at
once and asks only for the list and order. All the icons, the bulk of the traffic, are asked for again only
when nothing is saved; "Refresh from the watch" always asks for everything. The Watch3 leaves the faces the
user installed out of that answer (seen: a Mr.Time face), so an icon still missing is asked for by itself.
| reordering | P→W `mgr_clocks_order_res {deviceid, data}`: the phone's order file, unasked (ClockDataJsonMessenger.sendClockOrderXml :849; written by DataFileManager.writeWatchFaceOrderListXML :357) | `<Order><TotalCount/><Items/><HiddenItems/></Order>` |
| removing | P→W `mgr_wapps_uninstall_req {deviceid, packageName, companion_packageName:"null"}` (PMJSONSender.java:405) → W→P `mgr_wapps_uninstall_res {result: the package or "failure", reason, errorcode}`; removed when reason is 1 or 3, or errorcode 3 (PMJSONReceiver.HandleWappsUninstallResultResponse) | then the phone asks for the list again |

**clocklist** (watchface/model/parcer/DataParser.java:269-321): one `<item>` per face with
`AppName`, `PackageName`, `ClassName`, `ImageFileName` (the icon's name in the image arrays),
`SettingFileName`, `PreLoad`, `AppCategory`, `ClockType`, optionally `Version`, `supportAOD`,
`PushPrivilege`. **Order** (ClockListOrderParser.java:67-85): `<Items>` of `<PackageName>`,
optionally `<HiddenItems>` (hidden faces aren't listed).

**A new order** (`libclock-list`, decompiled): the watch writes the phone's order file and sets
`memory/wms/clocks_order` to 2; a second later the face list copies the file into its database, from
which it writes the file again after later changes. It never reports this. The question
`mgr_clocks_order_req` only sets the value to 3, on which the watch sends the file as it is: right
after an order it can hide the 2, and the old order comes back with the next change. So Watch Bridge
sends an order 1.5 s after the last move and asks 5 s after that (`OrderSync`, HOSTMANAGER.md §5.1).

**Removing is limited** to faces the watch lists as not preinstalled (`PreLoad` false) and not
showing, after the user confirms. `mgr_wapps_uninstall_req` stays in `HostManagerSession.FORBIDDEN`;
`removeFace` releases it once for that one request (the same one-shot release as the new-watch
setup's EULA message). Samsung's `mgr_watchface_uninstall_req` is only for its own preloaded
"pre-watchface" instances (ClockDataJsonMessenger.uninstallWatchFace :917) and isn't used.

Not implemented: customising third-party faces (`mgr_watchface_stylize_*`, below), photo faces
(`mgr_watch_gallery_*`), hiding and unhiding faces.

## Customising a face

**Customise** in a face's ⋮ menu (`FaceOptionsActivity`) changes the styles, colours and
complications of Samsung's built-in faces (`ClockType` `pre-watchface`), and only of the face showing,
as Samsung's app. Code: `FaceOptions.java` (the files), `HostManagerSession.faceOptions`,
`facePreview`, `modifyFace`; tests in `FaceOptionsTests`. From the Watch3 plugin and firmware
(R850XXU1DWK2: w-manager-service and watchface-service). Works on the test watch (0.0.36): the
change shows on the watch.

* **The options come with the app list.** `mgr_apps_info_res` carries two files per built-in face,
  inline, in parallel arrays: `settingnamearray`/`settingdataarray` hold `<pkg>_settings.xml` (the
  choices) and `resultnamearray`/`resultdataarray` hold `<pkg>_result.xml` (the current ones). The
  watch's own `mgr_clocks_list_req` carries the same, with the name key spelled `settinganmearray`.
  `mgr_clockslist_res` doesn't, so the screen asks for the app list when it has none.
* **Settings file:** `Application/Settings/Item name=… setting_type=…` with a `Title` (often a
  `@WDS_…` string id) and `Selection id=… [default="true"]` choices, shown by `DisplayContent`
  (`name` a label, `icon_color` `#AARRGGBB`, images by name). On the Watch3's faces the types are
  `layer_bigicon` (dial, hands), `layer_coloricon` (colours), `layer_smallicon_text` (complications),
  and a few lists, switches and backgrounds.
* **Result file:** `Application/Result version="2.0"/Item name=…/Selection id=…`, one per option;
  an option it doesn't list has the settings file's default.
* **Saving:** `mgr_watchface_modify_req {deviceid, PackageName, data: the whole result file, label:
  the face's name, imagedata: base64 PNG}`, plain. The watch writes the file and the picture (as the
  face's thumbnail) and only then tells its watch-face service, so **without `imagedata` nothing
  changes**. It answers `mgr_watchface_modify_res {result: the package, reason}` whatever happened,
  so Watch Bridge asks for the app list again, whose result file shows what the watch kept.
* **The picture:** `mgr_watchface_screenshot_req {deviceid, PackageName, data, label}`, tunnelled
  in `mgr_host_message_delivery_req {data}` to the watch-face service, renders the face with unsaved
  choices; the answer comes back tunnelled (`mgr_app_message_delivery_req`) as
  `mgr_watchface_screenshot_res {PackageName, imagedata: base64 JPEG}`. Watch Bridge shows it,
  converts it to PNG and saves with it; without an answer in 8 s it saves with the face's current
  thumbnail. (Samsung also turns a capture mode on and off around this,
  `mgr_watchface_screenshot_prepare_req {status}`; whether the picture needs it is unknown.)
* **Changed on the watch:** the watch sends `mgr_watchface_modify_req` with the new file and
  picture; Samsung, and Watch Bridge, keep both and answer `mgr_watchface_modify_res {result: the
  package, reason: "1"}`, secure. `mgr_watchface_icon_update_req {PackageName, imagedata}` is a new
  thumbnail, not answered.
* **What is offered:** list-type options (the types above but backgrounds, colour pickers and
  switches) and of them only choices with no sub-options (`SubItem`), no text to enter
  (`editable`) and no condition on the phone's apps (`conditional`: Samsung checks those against
  what the phone has). Anything else in the result file is kept as the watch sent it.
* **Care:** the watch uses `PackageName` as it is in its file paths, and stores the result file
  as it is. So only a face from the watch's own list is sent, names and ids must be of
  `[A-Za-z0-9._-]`, and every result file sent must parse against the face's settings file, with
  only the changed `Selection` replaced.
* **Third-party faces** made for Samsung's face engine (`ClockType` `3rd-edit`) use another path,
  not implemented: `mgr_watchface_stylize_begin_req {PackageName}` (tunnelled) starts the watch's
  editor without a screen and answers with a JSON list of `selections` and their `candidates`;
  `mgr_watchface_stylize_req {PackageName, selectionIndex, candidateIndex}` picks one;
  `mgr_watchface_stylize_end_req {PackageName, save}` ends it. Other third-party faces (`3rd`)
  can't be customised from the phone.

Unknowns: whether the watch also sends `mgr_clocks_list_req` after a removal; the root element and exact text of a real clocklist; whether `mgr_clock_set_idle_res`
also arrives when the face is changed on the watch; how large `mgr_apps_icon_res` gets.
