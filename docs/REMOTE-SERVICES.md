# Remote services

Every server Watch Bridge itself connects to, why, and what it sends. Watch Bridge has no server of
its own and no account. When code starts using a new remote service, add it here: the test run
("Every remote host in the code is listed in REMOTE-SERVICES.md") fails until it is.

Maintainers keep dated copies of what these services return outside the repository (the files
belong to their providers), so the formats stay known if a service disappears.

## Services Watch Bridge contacts

| Service | Hosts | When | What is sent | Notes |
|---|---|---|---|---|
| GPS assistance data | `gllto1.glpals.com`, `gllto2.glpals.com` (Broadcom: Galaxy Watch3 and the other `method 2` watches); `xtrapath1.izatcloud.net`, `xtrapath2.izatcloud.net`, `xtrapath3.izatcloud.net` (Qualcomm); `1.ssiloc.com` (LSI) | The watch sends `lbs-gps-plus-req`; a file is reused for 6 hours | A plain GET of a public file: nothing about you or the watch | Samsung's servers and paths (docs/services/LOCATION.md). Samsung uses `http://`; Watch Bridge uses `https://`. For Qualcomm, Samsung's hosts are `xtra1/2/3.gpsonextra.net`, and `xtra1` has no HTTPS; Qualcomm's `xtrapath1/2/3.izatcloud.net` serve byte-identical files (same checksums and ETags on 2026-12-10) over HTTPS, so Watch Bridge uses those. Files: Broadcom v5 122 KB, Qualcomm 27–61 KB, LSI 68 KB. |
| Weather | `api.open-meteo.com` | The watch's weather app asks for an update | The phone's location rounded to 2 decimals (about 1 km), and the weather locations you added (their coordinates, rounded the same way), all in one request | Free, no key (services/weather). |
| City search for weather locations | `geocoding-api.open-meteo.com` | You search for a city under Settings, Weather locations, and the phone has no geocoder or it fails | The name you typed and the phone's language | Free, no key (docs/services/WEATHER.md §8). |
| Time | `pool.ntp.org` (UDP 123) | The watch sends `lbs-ntp-time-req` | An SNTP request | As Samsung's plugin. |
| Check for updates | `github.com` | You tap "Check for updates" in Settings (not in the F-Droid and Google Play versions) | A request for this project's latest release page, with nothing about you, the phone or the watch | GitHub sees the phone's internet address, as with any visit. The page opens in your browser if you choose to |
| Place name for the weather | The phone's own geocoder (Android `Geocoder`, usually provided by Google) | With a weather update, and when you search for a city to add | The location, or the name you typed, through the phone's system | Skipped if the phone has no geocoder. |

## Not contacted by Watch Bridge itself

- **The watch's own connections through the web proxy.** While connected, the watch reaches the
  internet through the phone (services/webproxy). Watch Bridge forwards those connections to the
  hosts the watch chooses (Samsung's speech, push, weather and update servers; the list seen from a
  Galaxy Watch3 is in docs/services/WEBPROXY.md) and does not read or change what they carry.
- **Links you open.** The Play Store page for Samsung's app (`play.google.com`), the Tasks.org
  pages on Google Play and F-Droid (`f-droid.org`, offered when reminders are turned on without
  Tasks.org), this project's GitHub pages (`github.com`) and, from Help, the guide to other phone
  makers' background settings (`dontkillmyapp.com`) open in your browser or store only when you tap
  them.
- **Building and testing.** Only on a developer's machine or CI, never from the app: the Gradle
  wrapper (`./gradlew`) downloads Gradle from `services.gradle.org` (checked against the checksum in
  gradle/wrapper/gradle-wrapper.properties), and Gradle fetches the test libraries and the frame
  decoder's (JUnit, Hamcrest, org.json) from Maven Central (`repo.maven.apache.org`) and, for the
  debug APKs and Lint, the Android Gradle Plugin from Google's Maven repository (`dl.google.com`) and
  Maven Central, and for the API level check Animal Sniffer's Gradle plugin from the Gradle Plugin
  Portal (`plugins.gradle.org`) and its Android API data (Gummy Bears) from Maven Central. Release
  builds (`app/build-app.sh`) use Gradle too, so they fetch the Android Gradle Plugin and its aapt2
  the same way, and nothing else. Gradle checks everything it downloads against
  gradle/verification-metadata.xml, and CI checks the wrapper jar against Gradle's published
  checksum.
- **Identifiers, not servers.** `loinc.org`, `unitsofmeasure.org` and `terminology.hl7.org` appear in
  the ECG export as standard code-system names (`http://loinc.org` and so on) inside the exported
  data; nothing connects to them.
- **`apache.org`** appears in `http://apache.org/xml/features/disallow-doctype-decl`, the standard
  name of the XML parser setting that refuses a DOCTYPE in the watch's settings files
  (services/hostmanager/WatchSettings.java); nothing connects to it.
