# Cycle tracking ("Women's Health" on the watch), beta

How a Galaxy Watch3 (R850XXU1DWK2) gets cycle data from the phone, and what Watch Bridge does.
Code: `CycleSync.java` here (pure Java), `app/.../CycleBridge.java` (Health Connect),
`ShealthSync` (capability, SYNC_DATA) and `WatchRouter` (the watch's cycle message).
Tested on the real watch on 2026-12-11: with one period start entered on the phone, Women's
Health left its "turn on" screen and showed "next period in 18 days"; "period started" on the
watch reached Health Connect and the new estimate went back to the watch within a second.
Logging flow or symptoms on the watch, and deletions, are not tested yet.

Marks: **V** read in the code or seen in the watch's own log, **I** inferred.

## 1. The switch: the capability (V)

The watch's shealth-service reads `tracker_feature.cycle_message` from the phone's Samsung Health
capability (CycleTrackerController::OnHostTrackerFeatureCapabilityUpdated). Missing, it logs
"[cycle_message] key is not exist" and Women's Health says "You need to update Samsung Health on
your phone first". Samsung Health 6.24 sends (CycleConstants):

```json
"cycle_message": {"cycle_message": 1001, "cycle_prediction_based_on_skin_temperature": false}
```

With it, the watch says "Turn on Women's health in Samsung Health on your phone" until it has data
(§3). Its log then shows `cycleMessageVersion [0]` (printed before the update, I); it does not
matter. Watch Bridge sends the key only while cycle tracking is on.

The watch gets the capability when it connects, and keeps the answer (its Women's Health reads a
stored `host_support_cycle_tracking`, seen in the watch's log). Turning cycle tracking on while the
watch was connected therefore sent the cycle data (the watch left its "turn on" state) but Women's
Health still said "update Samsung Health" until the next connection (2026-12-14). Watch Bridge now
sends the capability again, unasked, whenever the setting changes while the watch is connected
(0.0.18), and the watch takes it (VERIFIED, 2026-12-14: with the watch connected, switching cycle
tracking off made Women's Health ask for a Samsung Health update, and switching it on made it open
at once). Installing an update restarts Watch Bridge and the watch reconnects, which also gives it
the capability.

## 2. The data: ordinary health-sync tables on channel 999 (V)

Cycle data rides the normal SYNC_DATA (SHEALTH-SIDE.md §2); no other channel. The phone sends
it in its SYNC_DATA after the watch's REQUEST_DATA, and pushes changes at once with
`request_module_list: "CYCLE"` in `device_info` and `message_info` (the watch logs "It's one-way
sync"). Every row has `datauuid`, `deviceuuid`, `pkg_name`, `create_time`, `update_time`.

| Wire table | Fields Watch Bridge sends | Notes |
|---|---|---|
| `com.samsung.health.cycle.flow` | `start_time` (local midnight as ms), `time_offset` (ms), `amount` 1 not specified, 2 light, 3 medium, 4 heavy, `spotting` 0 | one row per bleeding day; `spotting` 1 = bleeding outside a period |
| `com.samsung.shealth.cycle.prediction` (`shealth`, not `health`; stored in the watch's `com.samsung.health.cycle.prediction`) | `period`, `cycle` (days), `menstruation_start_date`, `menstruation_end_date` (ms at 00:00 UTC of the day), `fertile_window_start_date`, `fertile_window_end_date`, `ovulation_date` (sent as 0) | one row per cycle, §3 |
| `com.samsung.health.cycle.profile` | `last_start_date` (`YYYY/MM/DD`), `period`, `cycle` | |
| `com.samsung.shealth.preferences` | `{datauuid: "cycle.period_prediction", int_value: 1}`, `{datauuid: "cycle.fertile_window_prediction", int_value: 0}` | the watch stores both (meaning of the values I) |

The watch also has `com.samsung.health.cycle.{mood,symptom,sexual_activity,note}` (mood 1-10,
symptom 1-10, sexual activity = a row on that day). It sends what the user logs on the watch in
its own SYNC_DATA; the phone answers SUCCESS as for any table.

## 3. Leaving the "turn on" screen (V)

After each cycle sync the watch runs `CycleTrackerController::CheckOOBEStatus`:

* flow rows with `start_time <= end of today` (spotting 0), and
* prediction rows with `menstruation_start_date <= end of today` (local end of day, ms),
  newest first.

If either list is empty it stays on the "turn on" screen ("There is no available PredictionData
or FlowData ... PredictionDataSize [0]"). So **predictions must include the current cycle**, whose
start is today or earlier; future predictions alone are not enough. With one, it logs "Break OOBE
Status". Fertile window, ovulation, `time_offset`, `deviceuuid` and `pkg_name` are not checked.

## 4. "Period started" on the watch (V)

The watch sends a `type: "MESSAGE"` REQUEST from `com.samsung.tizengear.app.shealth.cycle` to
`com.samsung.mobile.app.shealth.cycle`, body
`{"version": 1000, "message": "set_start_period", "date": <ms>, "time_offset": <ms>}` (seen on the
watch, 2026-12-11). Samsung Health records the start, redoes its predictions and sends no reply;
Watch Bridge does the same and pushes the new tables at once. Its `set_delete_period` is ignored by
Samsung Health 6.24 too.

"Show on phone" on the watch needs `launch_support` in the capability; without it the watch logs
"Not support ShowOnMobile. 'launch_support' is not exist." With cycle tracking on, Watch Bridge
announces `{"support":true,"target_list":"tracker.cycle.survey"}`, both at the top level and in
`tracker_feature`, where Samsung Health has its own lists (`c50/c.java`, `c50/d.java`; the watch
stores one flag and one list, `launch_support` and `launch_support_target_list`). The watch then
sends a `REQUEST` to `com.samsung.android.app.shealth.wearable.launch` with
`{"action":"view","target_id":…,"device_id":…}` (Samsung Health's `WearableLaunchCommandBody`).
For the cycle survey Watch Bridge opens the period picker and answers `{"result": "SUCCESS"}`;
any other target gets `ILLEGAL_STATE` and a body without action `view`, target or device
`ILLEGAL_ARGUMENT`, as Samsung Health answers (`WearableLaunchManager`). Samsung Health itself
answers `ILLEGAL_STATE` to every request on Android 10 and later. A tap on the watch has not been
tried yet.

## 5. What Watch Bridge does

* **Off by default.** Settings: "Cycle tracking on the watch (beta)". It needs the
  full health sync on and Health Connect permission for periods (read and write menstruation, write
  spotting and sexual activity; on Android 15+ also history older than 30 days).
* **Periods live in Health Connect**, shared with any cycle app that writes and reads there.
  Watch Bridge reads the bleeding days of the last 400 days (MenstruationFlowRecord, and the days
  of MenstruationPeriodRecord) and groups days at most one day apart into periods.
* **The estimate is next periods only, no fertile window or ovulation.** Cycle length is a
  weighted average of the last 6 cycles (newest counts most), pulled towards 28 days with the
  weight of 2 cycles, so it starts at 28 and becomes yours as cycles are logged. Gaps under 15 or
  over 50 days are not counted as a cycle (usually a missed log). Period length the same way,
  starting at 5 days; a start logged alone does not count as a 1-day period. Sent: the current
  cycle and the next three (§3). The estimate is not a method of contraception, and the app says
  so.
* **No period yet:** turning cycle tracking on asks for the last period start (with Skip); when
  the watch connects with cycle tracking on and still no period, a notification asks (at most once
  a day). "Log a period start…" on the main screen (shown while it is on) enters one at any time.
* **From the watch to Health Connect:** flow days (amount kept), spotting
  (IntermenstrualBleedingRecord), sexual activity (SexualActivityRecord) and "period started" (a
  flow day of unknown amount). Mood, symptoms and notes have no Health Connect type and are not
  kept. The watch's row id of a flow day is kept, so it goes back under the same id; days the
  watch deletes are deleted in Health Connect. Days deleted on the phone are not yet removed from
  the watch.
* Cycle tables are kept out of the app's raw health dumps.

## 6. Open

* Logging on the watch: flow, spotting, symptoms, deletions.
* Where the watch offers "show on phone" for the cycle survey, and that its tap arrives as above.
* Whether the watch uses the profile and preference rows for anything shown.
