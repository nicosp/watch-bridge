# Phone -> watch: user profile, goals and settings (ch 999)

Companion to `HEALTH-WIRE.md` (plugin) and `SHEALTH-SIDE.md` (Samsung Health). This
file covers what the phone pushes **to** the Galaxy Watch3: the profile, goals and
settings. Tags: **VERIFIED** (read in code), **INFERRED**, **UNKNOWN**.

Paths (session scratchpad):

| tag | path |
|---|---|
| `W/` | `shealth/src/sources/com/samsung/android/app/shealth/wearable/` |
| `SRC/` | `shealth/src/sources/` |
| `BAD/<cls>/` | `shealth/bad/<cls>/sources/com/samsung/android/app/shealth/wearable/...` |
| `MF/` | `shealth/assets_x/assets/datamanifest/` |
| `CONST/` | `shealth/const/<Class>/sources/com/samsung/android/app/shealth/constant/` |
| `SP/` | `re/plugin-src/sources/com/samsung/accessory/goproviders/shealthproviders/` |

Samsung Health is 6.24.1.031 (`shealth/shealth-6.24.1.031.apk`).

## 0. Bottom line

* **The plugin sends nothing profile-related to a Watch3.** Its `ACTION_PROFILE_UPDATE`
  receiver only logs:
  `} else if (Constants.ACTION_PROFILE_UPDATE.equals(action)) { WLOG.i(... "Constants.ACTION_PROFILE_UPDATE"); }`
  (`SP/wearableconnection/HealthSAgent.java:102-104`). The legacy Gson
  `userProfile`/`pedometerProfile`/`goalProfiles` records (HEALTH-WIRE section 4.1) are
  watch-to-phone, and only on the dead legacy path. VERIFIED.
* **Samsung Health sends the profile and goals as ordinary table rows inside its own
  `SYNC_DATA` REQUEST** (WearableMessage `type:"DATA"`, body `SYNC_REQUEST`). This is the
  same codec as the watch's uploads (SHEALTH-SIDE section 2). There are no dedicated
  "profile" or "goal" messages. VERIFIED.
* **The watch chooses the tables.** The phone sends only the tables the watch lists in
  its capability `request_data_manifest` (else `2way_data`), plus `deleted_data` (and
  `wearable_settings` behind a feature flag) (`shealth/bad/sync.f/.../sync/f.java:82-111`).
  Each table is sent only if Samsung Health knows it as a two-way table
  (`W/data/provider/o.java:439-446`). VERIFIED.
  * **Capture the watch's capability first.** It lists exactly which phone tables the
    Watch3 wants.
* **Timing:**
  * as part of every phone-triggered sync (REQUEST_DATA then SYNC_DATA);
  * after the watch sends `REQUEST_DATA`;
  * on Samsung-Health-side **changes**: modules call a sync with their `RequestModule`.
    `USER_PROFILE` starts a two-way sync delayed by 1 s;
  * from the periodic scheduler.

  Rows are incremental: only rows updated since the per-table mark are sent, and the
  profile is resent whole when the mark is 0 or older than `sync_duration` days.
  VERIFIED (section 4).
* **If nothing is ever sent, the watch keeps its own on-watch profile and goals.** The
  watch also *uploads* a `user_profile` and its goal changes ("goal back-sync") to the
  phone, so the watch evidently holds its own copy (INFERRED; watch behaviour UNKNOWN).
  The phone's own advertised fallback goal is `default_target` 6000 steps
  (`CONST/PedometerDataConstants.java:75,105-106`).

## 1. Where it travels

* Envelope: a phone REQUEST, `type:"DATA"`,
  `sender:"com.samsung.android.app.shealth.wearable.syncmanager"`,
  `receiver:<watch sync_address.common_sync>`, `device:"10050"`. The body is
  base64(gzip) when the watch says `message_compression:true` (SHEALTH-SIDE sections
  2.1-2.2).
* **Body layout** built by `o.s()` (`W/data/provider/o.java:509-521`). VERIFIED:
  ```java
  jSONObject2.put("message_info", j());          // [{"action":"SYNC_DATA"}]   (:333-344)
  jSONObject3.put("device_info", f(true, ...));  // (:223-253)
  jSONArray.put(jSONObject2); jSONArray.put(jSONObject3); jSONArray.put(jSONObject);
  ```
  * The third element is **one object holding every table**:
    `{"com.samsung.health.user_profile":[...], "com.samsung.shealth.tracker.pedometer_recommendation":[...], "deleted_data":[...]}`.
    `g.o()`/`g.u()` add one key per table to the same `jSONObject`
    (`W/data/provider/g.java:306-321,398-407`).
  * The order is **message_info, device_info, data**. Watch uploads use one object per
    table instead. A watch parser that keys on names should accept either (INFERRED).
  * Wrapped as `{"SYNC_REQUEST":[...]}` unless the watch set `wm_body_key:"false"`.
* `device_info` for protocol >= 4.51 (`o.java:235-242`):
  `{"device":Build.MODEL,"device_type":0,"version":4.51,"last_sync_time":<pref>,"start_time":<oldest mark>,"end_time":<now ms>,"is_last_chunk":<bool>}`.
* Optional: one-way syncs add `"request_module_list":"WEIGHT, WATER"` (comma-joined
  `RequestModule` names) into `message_info[0]`. For device types
  10032/10035/10038/10040/10041 the same key also goes into `device_info`
  (`W/sync/m.java:382-409`, called at `:275-277`; the list is built in
  `W/sync/h.java:259-273`). The Watch3 (10050) gets it only in `message_info`.
* The watch replies RESPONSE `{"action":"SYNC_DATA","result":"SUCCESS"}`. Only then does
  Samsung Health commit the per-table marks (SHEALTH-SIDE section 2.5; `W/sync/e.java:193-217`).

## 2. Tables the phone can send (`WearableDataProviderConstants$TwoWayDataTable`, `W/data/provider/WearableDataProviderConstants$TwoWayDataTable.java:7-72`)

The second constructor argument is `mIsGoal`. VERIFIED.

| table | goal? | relevant to the request |
|---|---|---|
| `com.samsung.health.user_profile` | no | **profile** (section 3) |
| `com.samsung.shealth.tracker.pedometer_recommendation` | **yes** | **step goal** |
| `com.samsung.shealth.floor_goal` | **yes** | floors goal |
| `com.samsung.shealth.food_goal` | **yes** | water, caffeine (and calorie-intake) goals |
| `com.samsung.shealth.active_calories.goal` | **yes** | active-calorie goal (kcal) |
| `com.samsung.shealth.activity.daily_goal` | **yes** | active-minutes goal |
| `com.samsung.shealth.daily_activity.goal` | **yes** | Burn/Workout/Move goal |
| `com.samsung.shealth.sleep_goal` | **yes** | sleep goal (bed/wake time) |
| `com.samsung.shealth.body_composition_goal` | **yes** | body composition |
| `com.samsung.shealth.caloric_balance_goal` | no | weight-management goal |
| `com.samsung.health.height`, `com.samsung.health.weight`, `com.samsung.shealth.activity_level` | no | body measurements |
| `com.samsung.shealth.wearable_settings` | no | device settings (section 5) |
| `com.samsung.shealth.preferences`, `...service_preferences`, `com.samsung.health.device_profile` | no | misc |
| `water_intake`, `caffeine_intake`, `food_*`, `nutrition`, `calories_burned(.details)`, `exercise(.route/.routine/.pacesetter/...)`, `sleep*`, `stress.histogram`, `cycle.*`, `social.*`, `insight.message_notification`, `best_records`, `badge`, `pedometer_day_summary`, `floors_climbed`, `stand_day_summary`, `activity.day_summary` | no | data mirrored to the watch |

* Special query paths (`shealth/bad/data.provider.f/.../provider/f.java:185-223`):
  * `user_profile` -> `g.i()`;
  * `pedometer_recommendation` -> `A()`;
  * `floor_goal` and `food_goal` -> `C()`, plus the latest row per goal type;
  * `wearable_settings` -> `E()`;
  * `exercise.pacesetter`;
  * `calories_burned`.

  Every other table uses the generic column dump.

## 3. User profile: `com.samsung.health.user_profile`

### 3.1 Row format (VERIFIED, `W/data/provider/g.java:59-81,202-219,358-396`)
One row per profile key:
```json
{"datauuid":"00000000-0000-0000-0000-000000000008","key":"height","float_value":175.0,
 "pkg_name":"<pkg>","create_time":<ms>,"update_time":<ms>,"deviceuuid":"<uuid>"}
```
* `datauuid` and `key` come from the property (`g.java:362-363`).
* `pkg_name`/`create_time`/`update_time`/`deviceuuid` come from the DB row
  (`g.java:68-71`).
* The value goes in the single column named by the type: `text_value`, `int_value`,
  `long_value`, `float_value` or `blob_value` (`UserProfileConstant$Type.java:5-10`;
  `g.java:367-396`).
* A blob value is base64(gzip) when the watch has `blob_compression` (`o.java:127-136`).
* A key is skipped when it has no row in the time window (`g.java:63-66`).

### 3.2 Keys that may be sent (`o.p()`, `W/data/provider/o.java:448-482`)
The table gives each key's fixed `datauuid` suffix
(`SRC/com/samsung/android/sdk/healthdata/privileged/UserProfileConstant$Property.java:62-133`),
type and meaning (`MF/com.samsung.health.user_profile.xml:271-300`):

| key | uuid suffix | type | value convention |
|---|---|---|---|
| `country` | …01 | text | country code |
| `disclosure` | …03 | text | `"Y"`/`"N"` |
| `name` | …04 | text | nickname |
| **`gender`** | …05 | text | **`"M"` / `"F"`** (manifest "(F/M)"; `W/data/aggregator/WearableProfileDataSetter.java:31-33`) |
| **`weight`** | …06 | float | **kg** ("User weight in kg", manifest :276) |
| `weight_unit` | …07 | text | `"kg"` / `"lb"` (display preference) |
| **`height`** | …08 | float | **cm** ("User height in cm", :278) |
| `height_unit` | …09 | text | `"cm"` / `"in"` |
| **`birth_date`** | …0a | text | **`"yyyyMMdd"`** (manifest :281; parsed with `new SimpleDateFormat("yyyyMMdd")`, `o.java:356-375`) |
| `activity_type` | …0b | int | 180001 little/no, 180002 light, 180003 moderate, 180004 heavy, 180005 very heavy (`SRC/com/samsung/android/sdk/health/sensor/SProfile.java:35-39`) |
| `distance_unit` | …0c | text | `"km"` / `"mi"` |
| `temperature_unit` | …0d | text | `"C"` / `"F"` |
| `blood_glucose_unit` | …0e | text | (not needed) |
| `water_unit` | …14 | text | (not needed) |
| `dashboard_config` | …16 | blob (JSON) | Samsung Health home layout |
| `step_calibration` | …17 | blob (JSON) | "Pedometer calibration factors for Gear" |
| `food_auto_fill` | …1b | int | 0/1 |
| `iconx_step_calibration` | …1e | blob | earbuds |
| `stress_average` | …20 | float | |
| `gender_extended` | …22 | text | sent **only** if the watch capability has `tracker_feature.gender_extended.support:true` (`o.java:420-437,474-478`); values UNKNOWN |

* Unit strings come from `HealthDataUnit` (`SRC/com/samsung/android/sdk/healthdata/HealthDataUnit.java`:
  `"km"` :369, `"mi"` :511, `"cm"` :95, `"in"` :285, `"kg"` :332, `"lb"` :680,
  `"C"` :58, `"F"` :123).
* `gender` is still sent when `gender_extended` is supported. The "don't send gender"
  branch only logs and falls through to `case 1..18: return property` (`o.java:451-473`).
* `image`, `phone_number`, `social_id`, the migration times and the like are never sent
  (`default: return null`).
* The value columns are always canonical **kg and cm**. The `*_unit` keys are display
  preferences only. INFERRED from the manifest wording.
* The SDK's `HealthUserProfile.GENDER_MALE=1, FEMALE=2` ints
  (`SRC/com/samsung/android/sdk/healthdata/HealthUserProfile.java:12-14`) are an API
  view; the wire uses the text value.
* The legacy watch codes 190005/190006 (male/female) and 150001/170001/170003 appear
  only in the watch-to-phone legacy setter (`WearableProfileDataSetter.java:27-53`;
  `SProfile.java:50-51`).

### 3.3 Which rows go out
`f.u()` case user_profile -> `g.i(q(j, j, device), now, device)`
(`shealth/bad/data.provider.f/.../f.java:213-214`). Here `j` is the table's last-sync
mark. `q()` (`W/data/provider/b.java:216-230`):
```java
long k = o.k(System.currentTimeMillis()) - (Integer.parseInt(wearableDevice.l().z("protocol_feature", "sync_duration")) * 86400000);
if (j2 <= k) { return 0L; }
if (j < k || s < k) { j2 = 0; }
```
Then each key is read with `.setTimeAfter(start).setTimeBefore(now)` (`g.java:61`).

* **Incremental:** only keys changed since the mark are sent.
* **All keys** are sent on first sync (mark 0), and whenever the mark or Samsung
  Health's last sync is older than `sync_duration` days (the watch's own
  `protocol_feature.sync_duration`). VERIFIED.
* `Integer.parseInt` on a missing `sync_duration` would throw, so the code assumes the
  watch sends it (INFERRED).

### 3.4 Profile from the watch (reverse direction, for completeness)
* Samsung Health accepts watch `user_profile` rows through `checkProfileData`. It also
  mirrors height and weight into the `height` and `weight` tables
  (`shealth/bad/data.aggregator.WearableUnificationDataSetter/.../WearableUnificationDataSetter.java:351-416,634-635`).
* Upsert is by `datauuid`, with `update_time` deciding (`insertOrUpdatePossible`, :338).
  The newest edit therefore wins in both directions. INFERRED for the watch side.

## 4. Goals

### 4.1 Step goal: `com.samsung.shealth.tracker.pedometer_recommendation`
* Columns (`MF/com.samsung.shealth.tracker.pedometer_recommendation.xml:17-66`):
  * `datauuid`, `deviceuuid`, `pkg_name`, `create_time`, `update_time`;
  * **`set_time`** (epoch ms, "Recommendation update time");
  * `time_offset` (ms);
  * **`value`** (int, the daily step goal).

  All mandatory.
* Query `f.A()` -> `b.o()` (`W/data/provider/b.java:204-210`): rows with
  `update_time > limit`, `set_time != 0`, `pkg_name == "com.sec.android.app.shealth"`,
  and a `deviceuuid` in the set returned by `f.B()`. That set is phone/mobile-group
  devices, the "CHARM" type, `device_type -1`, or devices with `backsync_step_goal=1`
  (`shealth/bad/data.provider.f/.../f.java:55-99`). The window is `setTimeAfter(mark)`
  to `setTimeBefore(now)`.
  * Net effect: **goal changes made on the phone, or back-synced from a device, since
    the last sync.**
* Debug log of the value: `Log.i("shw", "goal : " + cursor.getInt(...))` (`f.java:154-163`).
  VERIFIED.
* The watch signals that it consumes this through capability
  `device_feature.pedometer` = a comma list containing
  `com.samsung.shealth.tracker.pedometer_recommendation` (`W/capability/a.java:303-328`;
  `W/capability/WearableDeviceCapability.java:635-640`, "isProvidingStepGoal").
  Back-sync from the watch is advertised by `tracker_feature.goal_backsync.pedometer.back_sync_support`
  (`W/capability/a.java:225-251`).

### 4.2 Other goal tables (columns from `MF/`; VERIFIED schema)

| table | goal columns | unit / meaning |
|---|---|---|
| `com.samsung.shealth.floor_goal` | `set_time`, `time_offset`, `value` int | floors per day (:49-64) |
| `com.samsung.shealth.food_goal` | `set_time`, `time_offset`, `goal_type` int, `goal_value` float, `goal_by` (never sent, `f.java:169`), `comment` | daily calorie-intake and water targets; `goal_type` codes UNKNOWN (water and caffeine both map to this table, `f.java:39-41`) |
| `com.samsung.shealth.active_calories.goal` | `start_time`, `time_offset`, `value` int 0..50000 | kcal per day (:136-153) |
| `com.samsung.shealth.activity.daily_goal` | `start_time`, `time_offset`, `value` int | active minutes per day (:50-66) |
| `com.samsung.shealth.daily_activity.goal` | `set_time`, `time_offset`, `type` int (Burn 1, Workout 2, Move 3, -1), `value` int | (:51-72) |
| `com.samsung.shealth.sleep_goal` | `set_time`, `bed_time`, `wake_up_time`, `sleep_time` (all epoch ms) | target bedtime and wake time (:51-72) |
| `com.samsung.shealth.caloric_balance_goal` | `set_time`, `goal_state` (0 stop, 1 on), `goal_type` (0 loss, 1 maintain, 2 gain), `start_weight`/`target_weight` kg, `weekly_target_diff`, `daily_target_adjust` | weight management |
| `com.samsung.shealth.activity_level` | `start_time`, `activity_level` (180002..180005) | |

* `floor_goal` and `food_goal` also append "the latest row with update_time <= limit"
  per goal type: types 1 and 2 for food, 0 for floor (`f.java:189-208`; query
  `b.l()` `W/data/provider/b.java:165-171`).
  * For goal tables the limit is `0` (`o.d()` returns 0 for these tables, `o.java:180-204`),
    so this extra row is effectively empty. The exact intent is INFERRED as baseline
    goals.
* **Goal and profile tables have no history-window limit.** `o.d()` returns 0 for
  `food_goal, caloric_balance_goal, floor_goal, height, user_profile, weight,
  preferences, stress.histogram, pedometer_recommendation, activity_level, ...`
  (`o.java:180-200`). Data tables are limited to `request_data_manifest.<t>.duration`
  days, or else `sync_duration` (`o.java:206-221`). VERIFIED.
* For goals, the watch-to-phone direction ("goal back-sync") is advertised by the phone
  as `goal_backsync:{"pedometer":{"back_sync_support":true,"default_target":6000},"floor":{...,10},"water":{...,8}}`
  and `goal_support:{"pedometer":1,"floor":1,"water":0}` (SHEALTH-SIDE section 1.2).

## 5. Settings: `com.samsung.shealth.wearable_settings`
* Added to every sync **only if** `FeatureManager.isSupported("WearableFramework_SettingsSupport")`
  (`W/sync/f.java:107-109`).
* The rows are key/value like user_profile (`key` plus `*_value`;
  `MF/com.samsung.shealth.wearable_settings.xml:36-89`). They are filtered to the
  connected device's `deviceuuid` and keys known to `WearableSettingConstants.Key`
  (`W/data/provider/o.java:255-295,377-418,550-568`).
* The keys are band-style (`shealth/const2/WearableSettingConstants/.../WearableSettingConstants.java:229-322`):
  `noti_*`, `inactive_alerts_*`, `workout_*`, `stress_auto_measure`, `hrm_auto_measure`,
  `hrm_elevated_hr*`, `hrm_low_hr*`, `breathe_*`, `sleep_auto_measure`, `exercise_*`,
  `target_*`, `guide_freq_*`.
* The non-feature path pushes settings only to types 10047/10048/10051 and TechnoGym
  (`SRC/r50/f.java:29-50`). **The Watch3 (10050) keeps these settings on the watch**
  (INFERRED); do not send.

## 6. When the phone sends (VERIFIED triggers)

| trigger | code |
|---|---|
| Phone-initiated sync `B(module)`: sends `REQUEST_DATA`, then its own `SYNC_DATA` with the tables above | `W/sync/h.java:433-477` (SHEALTH-SIDE section 2.4) |
| **Profile change:** `RequestModule.USER_PROFILE` gives a two-way sync **delayed 1000 ms** | `h.java:469-471` -> `W/sync/r.java:41-47` (`mVar.sendMessageDelayed(message, 1000L)`) |
| Other module changes: one-way `SYNC_DATA_FOR_ONE_WAY` with `request_module_list` | `h.java:479-526`; callers e.g. `RequestModule.WEIGHT` (`SRC/d40/i.java:106`), `WATER` (`SRC/com/samsung/android/app/shealth/tracker/water/TrackerWaterWearableSyncHandler.java:51`), `WEARABLE_SETTINGS` (`SRC/r50/f.java:32,48`) |
| Module ids | `W/sync/RequestResult.java:14-44`: `PEDOMETER_RECOMMENDATION(701600)`, `USER_PROFILE(701800)`, `FLOOR(701100)`, `SLEEP(701200)`, `WATER(700600)`, `DAILY_ACTIVITY(702100)`, `WEIGHT(700800)`, `WEARABLE_SETTINGS(701500)`, ... (the callers for goals live in non-decompiled dexes; INFERRED same pattern) |
| Watch sends `REQUEST_DATA` | phone replies SUCCESS, then sends `SYNC_DATA` (SHEALTH-SIDE section 2.4) |
| Periodic job | `W/service/WearableSyncScheduler.java` (15-minute floor) |
| Watch reports `last_sync_time == 0` (reset) | all marks reset, so everything is resent (SHEALTH-SIDE section 2.5) |

**On connect:** there is no dedicated push. A sync (and with it the tables) follows the
capability exchange or the scheduler (INFERRED).

**Echo suppression:** the generic row query skips rows whose
`deviceuuid`/`last_modifying_device` is the watch itself (`W/data/provider/b.java:231-252`).
Values that came from the watch are therefore not sent back.

## 7. If never sent
* The phone-side code has no requirement for it. Samsung Health sends these only when
  the watch asked (VERIFIED, section 0).
* The watch's reaction is **UNKNOWN**. Most likely it uses its on-watch profile (set
  during watch setup or in Samsung Health on the watch) and on-watch goal defaults
  (6000 steps is Samsung's default), so step counting continues. Calorie and distance
  maths would use the watch's own height, weight, gender and age, or Tizen defaults.
  INFERRED.
* Risk: if the watch's profile was never set, calories and stride may be off. Sending
  the profile once fixes that.

## 8. Minimum useful set for Watch Bridge
1. Parse the watch capability's `request_data_manifest` / `2way_data` /
   `device_feature`. Send only tables it lists.
2. On the first phone `SYNC_DATA` (mark 0), and whenever the user edits a value in
   Watch Bridge, send one body:
   ```json
   {"SYNC_REQUEST":[
     {"message_info":[{"action":"SYNC_DATA"}]},
     {"device_info":[{"device":"<Build.MODEL>","device_type":0,"version":4.51,"last_sync_time":<ms|0>,"start_time":0,"end_time":<now>,"is_last_chunk":true}]},
     {"com.samsung.health.user_profile":[
        {"datauuid":"00000000-0000-0000-0000-000000000005","key":"gender","text_value":"M","pkg_name":"com.sec.android.app.shealth","create_time":T,"update_time":T,"deviceuuid":"<phone uuid>"},
        {"datauuid":"00000000-0000-0000-0000-000000000008","key":"height","float_value":175.0, ...},
        {"datauuid":"00000000-0000-0000-0000-000000000006","key":"weight","float_value":70.0, ...},
        {"datauuid":"00000000-0000-0000-0000-00000000000a","key":"birth_date","text_value":"19900131", ...},
        {"datauuid":"00000000-0000-0000-0000-00000000000c","key":"distance_unit","text_value":"km", ...},
        {"datauuid":"00000000-0000-0000-0000-000000000009","key":"height_unit","text_value":"cm", ...},
        {"datauuid":"00000000-0000-0000-0000-000000000007","key":"weight_unit","text_value":"kg", ...},
        {"datauuid":"00000000-0000-0000-0000-00000000000b","key":"activity_type","int_value":180002, ...}],
      "com.samsung.shealth.tracker.pedometer_recommendation":[
        {"datauuid":"<uuid>","deviceuuid":"<phone uuid>","pkg_name":"com.sec.android.app.shealth","create_time":T,"update_time":T,"set_time":T,"time_offset":<tz ms>,"value":8000}]}]}
   ```
   * Field set and layout: VERIFIED.
   * `pkg_name` = `"com.sec.android.app.shealth"`: Samsung filters on it for
     recommendations, and the watch may also (INFERRED).
   * `deviceuuid` must be a stable 10-36 character id for "the phone". Its registration
     is in `com.samsung.health.device_profile`, which may also need to be sent (UNKNOWN).
   * Optional goal rows go in the same object, in their `MF/` columns: `floor_goal`,
     `active_calories.goal`, `sleep_goal`.
3. Expect a RESPONSE `SUCCESS`. Store our per-table marks only then.
4. Accept watch-originated `user_profile` and goal rows (back-sync) and adopt them if
   their `update_time` is newer.

## 9. UNKNOWNs
1. Which phone tables the Watch3 lists in `request_data_manifest` / `2way_data` /
   `device_feature` (capture its capability).
2. The watch's behaviour without phone profile or goals (fallbacks, nag screens).
   Partly answered 2026-12-14 from the real watch: with no phone profile or goal rows, steps,
   floors and goals still sync (FINDINGS §72), and the watch keeps its own profile rows
   (`ProfileDataJsonBuilder` logs "don't send profile item" for rows whose `update_time` is 0).
   Its calorie fallbacks and any nag screens are still open.
3. `gender_extended` values; `food_goal.goal_type` codes; the exact
   `step_calibration` / `dashboard_config` blob JSON.
4. Whether the watch validates `pkg_name`, `deviceuuid` (or needs a
   `com.samsung.health.device_profile` row for the phone) or `datauuid` formats.
5. The goal-module callers (in classes2-4, not decompiled), and therefore exactly
   which UI actions trigger a goal sync. The pattern is INFERRED from the WEIGHT and
   WATER callers.
6. The intent of the `floor_goal`/`food_goal` "latest row before limit" add-on when the
   limit is 0.
