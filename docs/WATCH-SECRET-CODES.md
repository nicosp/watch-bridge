# The watch's secret codes (Galaxy Watch3, Tizen)

Samsung's test menu (`com.samsung.testmode`) on the Galaxy Watch3 recognises the codes below. Type
one on the keypad of the watch's **Phone** app (or the emergency keypad). Read from the firmware
R850XXU1DWK2 (the code table in `testmode`, 139 entries); other watches and firmware may differ.

**Tried on a retail Watch3 (2026-12-17): `*#0228#` and `*#1234#` open.** The others are not tried
yet. Each code is checked against a factory licence first (in Samsung's `libkstr-parser`, not in our
firmware copy), so on a retail watch some may still do nothing. Watch Bridge can't open these: the phone protocol has no message for it.

**Careful.** The test menu is for Samsung's factory and service centres. Codes marked ⚠ change the
watch (wipe, reboot, factory or debug modes, identifiers); don't use them unless you know what they
do. The first group is safe to look at.

## Information and checks (look, don't change)

| Code | Opens |
|---|---|
| `*#1234#` | Software versions (AP, CP, CSC). Works on a retail Watch3 |
| `*#12580*369#` | Software and hardware versions |
| `*#1111#` | Factory test software version |
| `*#2222#` | Factory test hardware version |
| `*#2663#` | Firmware versions (Bluetooth, Wi-Fi, touch); has a touch firmware update ⚠ |
| `*#0228#`, `*#2218#` | **Battery status**: voltage, average voltage, resting voltage (FOCV), temperatures, wireless charger state, and **Quick start** (the battery gauge re-estimates the charge from the resting voltage). `*#0228#` works on a retail Watch3 |
| `*#06#` | Serial number |
| `*#03#` | Unique number (CID) |
| `*#7676#` | Serial and other numbers |
| `*#4943#` | Hardware ID |
| `*#5238973#` | Screen panel type |
| `*#87243#` | USB ID |
| `*#0782#` | Real-time clock |
| `*#1105#` | Failure history |
| `*#23646#` | Overheat control state |
| `*#0842#` | Vibration test |
| `*#0283#` | Audio loopback test (microphone to speaker) |
| `*#8778378#` | Touch screen data |
| `*#9998*3288#` | Input counters (button and bezel presses) |
| `*#272447#` | Processor chip test |
| `*#35789#` | MCD test |
| `*#0*#` | **Hardware test menu** (screen colours, touch, sensors, vibration, speaker): the factory app |
| `*#7353#` | Quick self test: the factory app |
| `*#0482#`, `*#1679#`, `*#2788378#`, `*#7547#` | Factory test app screens |
| `*#250#`, `*#251#` | Factory test service |

## Settings and calibration ⚠

| Code | Opens |
|---|---|
| `*#22235#` | Accelerometer calibration |
| `*#42663#` | Screen gamma setting |
| `*#7594#` | Device settings (screen lock, power-off, low battery and temperature popups) |
| `*#6472#` | Miscellaneous settings |
| `*#2476633#` | Flight-mode configuration (Wi-Fi or NFC left on) |
| `*#12345#`, `*#46744674#` | Factory mode on/off |
| `*#0808#`, `*#7284#`, `##3424#` | USB and UART (debug port) routing |
| `*#232331#`, `*#232337#`, `*#533880#`, `*#533881#`, `*#533883#`, `*#533884#` | Bluetooth test mode |
| `*#232338#`, `*#232339#`, `*#526#`, `*#528#` | Wi-Fi test |
| `*#638#` | Tethering test mode |
| `*#467#`, `*#77467#` | IMS (voice over LTE) settings |
| `*#272*0*#` | CSC SIM test |
| `*#243203855#`, `*#272*719434266344#` | CSC pre-configuration (region settings) |
| `*#9920#` | CSC verifier |
| `*#745#` | MMS user-agent setting |
| `*#833#` | TDF |
| `*#248659#` | QR code reader |
| `*#537#` | Knox enrolment service |
| `##366633#` | Device-management mode |

## Logs

| Code | Opens |
|---|---|
| `*#9900#`, `*#0514#`, `##564#` | Log dump: create, copy out or delete the watch's logs |
| `*#3867#` | Run a log dump |

## Don't use ⚠

| Code | Does |
|---|---|
| `##25327#` | Clears the device |
| `*#350#` | Reboots the watch |
| `*#33842343#` | Creates a device ID |

## For other models

These codes open apps the Bluetooth Watch3 doesn't have (LTE models, phones or carriers), so on
it they do nothing: `*#0011#`, `*#0599#`, `*#1100#`, `*#2263#`, `*#2580#`, `*#9090#`, `*#9999#`,
`*#8888#`, `*#7465625#` and the other telephony test codes (`##…#`, `#7465625*…#`, `*2767*…#`,
`**…`, `*123456#`, `*147359*682*`, `*#197328640#`, `*#22558463#`, `*#27663368378#`, `*#272886#`,
`*#32489#`, `*#327836#`, `*#33725327#`, `*#3745#`, `*#3746#`, `*#4238378#`, `*#727728#`), the
messaging ones (`*#9876#`, `*#2627#`, `*#3282*727336*#`, `*#273283*255*…#`), `*#28346#` (audio
tuning), `*#6328378#` (NFC test), `*#7364#`, `*#8736364#`, `##66264#`, `##873283#` (device
management), `*1232580#` (network clock) and `*#*#77777#*#*`, `*#3214789650#`.
