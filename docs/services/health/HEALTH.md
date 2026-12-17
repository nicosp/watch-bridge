> **Superseded in part (2026-11-24).** This was the first, plugin-only look at health. The real
> wire format and its implementation are in HEALTH-WIRE.md (the plugin side) and SHEALTH-SIDE.md
> (the Samsung Health side). The Parcelable records below are the old Gear sync's IPC records,
> not the Watch3's wire form. Current status: "Status" below.

# Health sync (shealthproviders) — spec (heavy tier)

Health is the one service that CANNOT be fully spec'd from the plugin alone: the
deep data serialization lives partly in the Samsung Health app
(`com.sec.android.app.shealth`), which is not in this decompile. The plugin
is a bridge. What IS extractable:

## Channel & capability
- SAP: `/system/watch_pedometer`, channel 999, the phone as consumer, reliability off,
  `secureSend` (docs/services/SAP-REGISTRY.md; 4562 is only the SDK's default channel constant).
- Capability: the watch's `wearable_manager` capability request and the phone's answer
  (HEALTH-WIRE.md §5). `shp_mobile_samsung_health_capability_*` is a SharedPreferences key
  prefix on the phone, not a message.
- Control/status on the host-manager bus: `health_status`, `health_noti_count`,
  `health_noti_time`, `health_provider_country_code`.

## Sync framing (from the datainfo models)
Request/response with headers + typed data bodies:
- WearableRequestHeader / WearableRequestData  (phone -> watch)
- WearableResponseDataHeader / WearableResponseData (watch -> phone)
- SADeviceInfo / SADeviceInfoBody, SACapability

## Data record models (VERIFIED field sets — Parcelable models)
| Record | key fields |
|---|---|
| PedoResultRecord | TotalStepCount, WalkStepCount, RunStepCount, Distance, Calory, Speed, timeCreated |
| SHeartRateResultRecord | heart rate + TimeStamp |
| SleepResultRecord / SleepInfo | start/end, duration, sleep stages |
| StressResultRecord | stress score + TimeStamp |
| SCoaching* / exercise records | exercise type, distance, duration, training-effect, goals |
| UserProfile / SUserProfile | user bio (height/weight/age/gender) for calorie calc |
| UVResultRecord | UV exposure |

Most records share: TimeStamp/StartTime/EndTime (long, epoch ms), Distance
(double, m), Calory (double, kcal), Duration (long, ms).

## Status

**Implemented** (HEALTH-WIRE.md §5, SHEALTH-SIDE.md §6):

- `services/health/HealthWireCodec.java`: the plugin side (COMP framing, the capability answer,
  the tile viewer's daily summary).
- `services/health/ShealthSync.java`: the Samsung Health side (SYNC_REQUEST / SYNC_RESPONSE and
  the JSON table rows: steps, heart rate, sleep and sleep stages, exercise, floors, stress), with
  the older protocols (message version 4.01, protocol below 4.51).
- Routed by `WatchRouter`, stored by `app/.../HealthBridge` and `health/HealthWriter`.
- Tests: `HealthWireTests`, `ShealthSyncTests` (run-all-tests.sh), the simulated watch's health
  stage, and `app/src/test/java/HealthMappingTests`.

Health sync is on only where the phone has the platform Health Connect service (Android 14+);
otherwise it is off and the watch isn't asked for health data. "Full history" (the
`health_full_sync` switch, on by default) answers as Samsung Health; the tile viewer's daily
summary is only a fallback: it is requested only from a watch that has not sent the full-sync
capability (a Watch3 ignores the request, HEALTH-WIRE.md section 0), and once the full sync has
delivered a day's step bins, that day's summary is deleted and no more summaries are written.

On a real Galaxy Watch3 (FINDINGS §71), steps, heart rate and blood oxygen reach Health
Connect with the watch's values. Sleep and exercise are not checked yet.

## Storage: Health Connect, NOT Samsung Health (open interop)

Watch Bridge writes the watch's health values to Android **Health Connect**, through the
platform `android.health.connect` API (not the androidx library): the standard open on-device
health store, which FOSS apps and Gadgetbridge also read and write.

`health/HealthWriter.java` writes, upserted by the watch's record id (`clientRecordId` =
`wb:<kind>:<datauuid>`):

| watch table | Health Connect record |
|---|---|
| pedometer step count | StepsRecord + DistanceRecord + ActiveCaloriesBurnedRecord |
| heart rate | HeartRateRecord |
| sleep + sleep stages (codes 40001–40004) | SleepSessionRecord with stages |
| exercise | ExerciseSessionRecord (+ its calories) |
| floors climbed | FloorsClimbedRecord |
| blood oxygen (`tracker.oxygen_saturation`, `spo2` 0–100) | OxygenSaturationRecord |
| stress | no Health Connect type: not written |

`HealthMapping` / `HealthSample` (with `HealthMappingTests`) are the original neutral mapping;
the app writes through `HealthWriter` from `ShealthSync` records.
