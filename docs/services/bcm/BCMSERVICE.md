# /system/bcmservice: the Bluetooth feature exchange

**Implementation:** `services/bcm/FeatureExchange.java` (codec), wired in `WatchService`
(`startFeatureExchange`, `onFeatureExchange`); tests `services/src/test/java/FeatureExchangeTests.java`.
Declared in `SapService.defaults()`.

**Why it matters:** a real Galaxy Watch3 (SM-R850, firmware R850XXU1DWK2, SAP version 1025)
does not open the host-manager connection until this exchange has run. Without it the watch
stays on "Continue on your phone" during new-watch setup, and a normal connection never reaches
the host manager. Measured on 2026-12-10 (FINDINGS §71): the watch opened `/system/hostmanager`
about 50 ms after its last feature-exchange reply.

Source: the Watch3 plugin's `hostmanager/connectionmanager/sap/` (`DataExchanger.java`,
`DataBuilder.java`, `DataExchangeController.java`, `SAAgentServiceV2.java`). The same
`DataBuilder` appears in the gear o/p/g/r plugins. Below, `DB` means `DataBuilder.java` and `DX`
means `DataExchanger.java`.

## Service

| Profile | Phone role | Channel | Reliability | Rate / priority | Version |
|---|---|---|---|---|---|
| /system/bcmservice | consumer (the phone opens it) | 222 | disable | low / high | 2 |

From `res/xml/hmaccessoryservices_new.xml` (service implemented by `SAAgentServiceV2`). The
watch's provider advertises version 2.0 (observed).

During discovery the watch asks the phone specifically for `/system/bcmservice` (a one-profile
query after its main one). That question was the clue that led here.

## When

Samsung's phone runs it right after the SAP link is up: it finds the peer and requests the
connection (`DataExchangeController.java:197-218`), then calls `DX.doFeatureExchange`
(`DX:163-176`). Watch Bridge opens it with the other consumer services at the end of capability
discovery (`SapConnection.connectConsumerServices`), and starts the exchange when the
connection is accepted.

The request must reach the watch after the phone has answered the watch's discovery query:
earlier, the watch doesn't know the phone's component yet and refuses with status 1. Watch Bridge
waits for that (FINDINGS §71).

## Records

Several records may share one SAP payload (parse loop `DB:212-238`):

```
+0 len   u8   record length including these 4 bytes
+1 main  u8   1 generic, 2 Bluetooth, 6 Wi-Fi P2P
+2 sub   u8
+3 type  u8   1 request, 2 response, 3 error response, 4 notification
+4 data  len-4 bytes (text in UTF-8, or one byte)
```

## The phone's opening requests (`DB.sendRequestData`, `DB:149-167`)

`2/1` Bluetooth version and `2/5` supported services always. When the watch's bcmservice is
version 2.0 the phone also asks `1/5` network types, `2/6` random LE address, `6/2` Wi-Fi P2P
MAC and `2/7` RSSI. Samsung starts a 4-second timer at the same time (`DX:168-170`).

## The phone's answers to the watch's requests

The phone answers every request record in one payload (`DB:937-943`):

| Request | Answer | Samsung source |
|---|---|---|
| 1/1 platform name | `"Android"` | `DB:754-776` |
| 1/2 platform version | SDK level as text | `DB:778-800` |
| 1/3 manufacturer | `Build.MANUFACTURER` (Samsung); Watch Bridge: the "Phone maker told to the watch" setting, "samsung" by default | `DB:802-829` |
| 1/4 PDU version | `"1.5"` | `DB:831-855` |
| 2/1 Bluetooth version | one byte, the local Bluetooth version | `DB:857-859` |
| 2/2 Bluetooth address | the adapter address as text | `DB:861-893` |
| 2/4 class of device | `CC BB AA`, a fixed value | `DB:94-96` |
| 2/5 supported services | bitmask: 1 BLE autoconnect, 2 auto-lock, 4 power save, 8 random LE address (Bluetooth 5 only) | `DB:895-905` |
| 6/17 Wi-Fi Direct connect | Samsung connects Wi-Fi Direct, or answers `6/17/3` (error) without the watch's P2P address or when busy; Watch Bridge answers `6/17/2` only with its Wi-Fi Direct setting on and usable, else `6/17/3` ([docs/re/WIFI-DIRECT.md §9](../../re/WIFI-DIRECT.md)) | `DB:598-608`, `WifiP2pHandler.onConnectRequested` |

The Galaxy Watch3 keeps the manufacturer (weconnd `wc_device_set_manufacturer`, saved in
`file/private/weconn/connected_manufacturer`). `wc_device_is_other_manufacturer_using_android`
(an Android phone whose manufacturer, upper-cased, isn't `SAMSUNG`) changes one thing seen so far:
what the watch does when the link drops while the call-audio (HFP) link is still up.

Watch Bridge sends Bluetooth version 5, supported services 7, and an empty address (a normal
app cannot read the adapter address). It does not answer `2/6` or `6/2`, and the watch carried on
regardless. With Wi-Fi Direct on, the phone sends its Wi-Fi Direct MAC (`6/2/2`, a placeholder
when Android won't give it) unasked before each Wi-Fi Direct connect; the watch needs it to tie
the Wi-Fi Direct link to the phone ([docs/re/WIFI-DIRECT.md §9](../../re/WIFI-DIRECT.md)).

Observed from the watch, in its first payload: requests `2/2 2/5 2/6 2/1 1/3 6/2` and a
notification `2/35`. Its responses: Bluetooth version 4, supported services `0x0f`, network
types `"bluetooth nfc wifi"`, random LE `00`, its Wi-Fi P2P MAC as text, and RSSI as text.

The watch sends `6/17/1` later in the connection, not in its first payload: before it sends a
picture or file while its Wi-Fi is on. Unanswered, it waits 60 s before using Bluetooth; on
`6/17/3` it switches Wi-Fi Direct off (FINDINGS §74). All the Wi-Fi Direct records (main 6), and
the SAP link over TCP that follows them, are in [docs/re/WIFI-DIRECT.md](../../re/WIFI-DIRECT.md).

## Success

Samsung counts the watch's responses to `1/5`, `2/1` (non-zero), `2/5` and `6/2` within one
payload. It needs 4 for version 2.0, otherwise 2 (`DB:241-250`). With fewer it fails the
exchange and tears down the watch's connections (`ServiceController` command 36). Watch Bridge
only logs the result ("complete"). Samsung keeps the connection open afterwards for later
notices (disconnect `2/20`, `2/21`; HFP slot `2/32`, `2/33`), and so does Watch Bridge. It
ignores those notices.

## Open

- What the watch's `2/35` notification means.
- Whether leaving `2/6` and `6/2` unanswered matters for anything later. (Wi-Fi Direct needed
  the phone's MAC, which Watch Bridge now sends unasked as `6/2/2`; see above.)
