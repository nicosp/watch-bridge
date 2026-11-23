# Health sync (shealthproviders) — spec (heavy tier)

Health is the one service that CANNOT be fully spec'd from the plugin alone: the
deep data serialization lives partly in the Samsung Health app
(com.samsung.android.service.health), which is not in this decompile. The plugin
is a bridge. What IS extractable:

## Channel & capability
- SAP channel id: 4562 (DEFAULT_SAP_CHANNEL_ID) / 999 (provider default).
- Capability handshake: `shp_mobile_samsung_health_capability_*` + SACapability
  record — phone & watch exchange supported data types/versions first.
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

## TODO(capture) + external
- The exact BINARY wire layout of WearableRequestData/WearableResponseData
  (field order/types) — capture required.
- The capability negotiation payload.
- Whether records are protobuf, length-prefixed structs, or a custom TLV — the
  records here are Parcelable (plugin<->SHealth IPC), NOT necessarily the wire form.
- The Samsung Health app half of the protocol is out of scope of this decompile;
  a capture of a real sync is the only way to pin the wire format.

## Status
Data MODEL spec'd (record types + fields). Wire codec deferred: unlike other
services, it needs both a capture AND the Samsung Health app to finish. Lower
priority than daily-driver features (notifications/calls/media), which are done.

## Storage: Health Connect, NOT Samsung Health (open interop)

We do NOT need Samsung Health as the sink. Write the watch's health values to
Android **Health Connect** (androidx.health.connect) — the standard open on-device
health store (replaced Google Fit, June 2025). FOSS apps and Gadgetbridge read/
write it, so the data is portable and no proprietary store is involved.

This splits health cleanly into two independent problems:
1. RECEIVE (watch -> values): still needs the watch wire format = TODO(capture)
   + possibly the Samsung Health app. The HARD part.
2. STORE (values -> Health Connect): SOLVED, standard API, no reverse-engineering.
   app/src/.../health/: HealthSample (neutral record), HealthMapping (watch
   record -> Health Connect record incl. unit/zero-value rules; 15 unit tests),
   health/HealthWriter.java (platform android.health.connect API; the old HealthConnectWriter.kt was removed).

Mapping:
| watch record | Health Connect record |
|---|---|
| PedoResultRecord (steps/dist/cal) | StepsRecord + DistanceRecord + ActiveCaloriesBurnedRecord |
| SHeartRateResultRecord | HeartRateRecord |
| SleepResultRecord | SleepSessionRecord (+ stage records) |
| StressResultRecord | (no HC type — keep in app DB or drop) |

So even without finishing the health wire format, the storage half is done and
tested; and once (1) is captured, health data flows straight into the open
ecosystem.
