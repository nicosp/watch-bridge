# Wi-Fi Direct file transfers (phone and Galaxy Watch3)

Samsung's phone and the Galaxy Watch3 can move files over Wi-Fi Direct instead of Bluetooth:
pictures from the watch, and music and photos to it. Wi-Fi Direct here is not a separate file
protocol. The two sides form a Wi-Fi Direct group, the phone opens a TCP connection to the
watch, and on that socket they run a **second, complete SAP link**: the same framing, peer
description, WSM login, service discovery and SAFT file transfer that Watch Bridge already runs
over Bluetooth. Applications then see a second peer agent for the watch, with transport type
Wi-Fi, and send files to it.

Watch Bridge implements it, off by default (§9). With the setting on it works for pictures from
the watch (0.0.13, about 10 s from the tap to the picture on the phone); sending photos and music
to the watch over it is not tried yet. With the setting off it answers the watch's request with
"can't" (`6/17/3`), so the watch uses Bluetooth at once (FINDINGS §74).

Sources, read 2026-12-14:
- Phone: the Galaxy Watch3 plugin's HostManager, `connectionmanager/` (`WifiP2pHandler` WPH,
  `WifiP2pEventHandler` WPEH, `sap/DataBuilder` DB, `SAPEventHandler` SAPEH); Samsung Accessory
  Service (`connectivity/ip/SAWifiConnection`, `SAWifiSelector`, `utils/SAFrameworkUtils`,
  `safiletransfer/FileTransferUtil`, `TransportTypeChecker`); the music and gallery senders.
- Watch: firmware R850XXU1DWK2: `weconnd`, `weconn/mod_p2p.so`, `weconn/mod_sap.so`,
  `sapd/tcp.so`, `libsap.so.1.14.1`, `libsap-client-stub-api.so`, `w-gallery-consumer`,
  `music-transfer-service`; and a real watch log of one "Copy to phone" (FINDINGS §74).

VERIFIED = read in code; INFERRED = reasoned, not read or seen.

## 1. Messages: the feature exchange, main 6 (Wi-Fi P2P)

The control messages are feature-exchange records on `/system/bcmservice`, channel 222, over
the Bluetooth SAP link ([docs/services/bcm/BCMSERVICE.md](../services/bcm/BCMSERVICE.md)): `len, main,
sub, type, data`, `len` counting the 4 header bytes. Types: 1 request, 2 response (OK), 3 error
response, 4 notification. Sub-commands (DB:69-75; watch `wc_pdu_sub_command_to_string`), VERIFIED:
1 version, 2 MAC address, 3 IP address, 17 connect, 18 disconnect, 19 cancel connect,
20 IP address assigned / connection completed.

| Record | From | Data | Meaning and effect | Source |
|---|---|---|---|---|
| `6/2/1` | either | none | "Your Wi-Fi Direct MAC?" The watch asks in every feature exchange; the phone asks when the bcmservice version is 2.0. | watch `__send_feature_exchange_request`; DB:158-159 |
| `6/2/2` | either | MAC as 17 lower-case ASCII characters, no NUL | The answer. The watch sends its Wi-Fi Direct MAC (its device MAC with the locally-administered bit set). The phone must connect to this address. The watch keeps the phone's only for cancel and disconnect. | watch `__get_mac_address`; DB:567-596 |
| `6/2/3` | either | none | No MAC. On the phone, later Wi-Fi Direct requests fail as "not supported". | DB:589-594 |
| `6/17/1` | watch | none | The watch wants Wi-Fi Direct. It has already switched Wi-Fi Direct on and is listening (§3). | watch `__connect`; DB:598-602 |
| `6/17/2` | phone | none | Accepted. **The watch ignores it**: it only waits for the Wi-Fi Direct connection. Samsung sends it at once, before the link exists. | watch `__event_sap_consumer_recv_p2p_data_cb`; WPH:154-156 |
| `6/17/3` | phone | none | Refused. The watch cancels, switches Wi-Fi Direct off and its app falls back to Bluetooth at once. | same; WPH:138-153 |
| `6/17/1` | phone | none | The phone wants Wi-Fi Direct (it is about to send files). The watch switches Wi-Fi Direct on, listens, and answers `6/17/2`, or `6/17/3` if it can't. A second request while one is pending is ignored. | watch `__activate`; WPH:401-411 |
| `6/3/1` | phone | none | "Your IP?" Samsung sends it once the watch has joined its group, and only when the phone itself is a Samsung. | WPH:792-795; DB:997-999 |
| `6/3/2` | watch | IP as ASCII text, no NUL | The watch's Wi-Fi Direct IP. `6/3/3` if it has none. | watch `@0x2efc` case 3; DB:632-643 |
| `6/20/4` | watch | IP as ASCII text, no NUL | Sent **unasked** as soon as the link is up and the watch is listening on TCP. Samsung's phone ignores it on Samsung phones (it uses `6/3`) and uses it on other phones. | watch `@0x1e0c`; DB:652-666 |
| `6/19/1` | phone | none | Cancel a connect in progress. The watch cancels and answers `6/19/2` or `6/19/3`. | watch case 19; WPH:825-854 |
| `6/18/1` | either | none | "Tear down." The other side answers `6/18/2` (yes) or `6/18/3` (still in use, no). | watch `__disconnect`; DB:610-630 |

There is no "ready" record from the phone: the watch considers the link ready when the TCP SAP
link comes up (§4).

## 2. The Wi-Fi Direct group

- **The phone is the group owner.** It connects with the public Android API:
  `WifiP2pManager.connect(channel, config)` with `config.deviceAddress` = the watch's MAC from
  `6/2/2`, `config.wps.setup = WpsInfo.PBC` and `config.groupOwnerIntent = 15` (WPH:430-437).
  Before that it runs `discoverPeers` and waits for the watch's MAC in the peer list (WPH:626-637).
  It never calls `createGroup` and never asks for a persistent group. VERIFIED.
- **The watch only listens.** When it switches Wi-Fi Direct on it sets group-owner intent 1
  (prefers to be the client), auto-connection mode on (accepts an incoming connection without a
  prompt) and starts listen-only discovery with no timeout (`__wait_for_connection`). It never
  searches and never connects out. It does not check that the connecting peer is the phone it
  knows. VERIFIED (the meaning of auto-connection mode is INFERRED from Tizen's API).
- Addresses: the group owner (the phone) gives the watch its address. The watch reads the phone's
  IP from the Wi-Fi Direct peer information, not from SAP (`@0x1e0c`). VERIFIED. That Android's
  group owner hands it out by DHCP is INFERRED (the watch also tries EAPOL IP configuration, which
  failed in the real log).
- Samsung's phone also switches Wi-Fi Direct (or Wi-Fi) on itself when it is off, with
  Samsung-only calls (`semEnableP2p`) on Samsung phones up to Android 12, and switches it back
  off afterwards if it did so (WPH:440-477). An ordinary app cannot switch Wi-Fi on (Android 10
  and later); it can only use Wi-Fi Direct while Wi-Fi is on. INFERRED (Android rule).

## 3. When the watch asks for Wi-Fi Direct

- weconn (`mod_p2p __connect`) requires the Bluetooth link to be up. If the Wi-Fi Direct SAP link
  already exists it is reused; otherwise weconn switches Wi-Fi Direct on and sends `6/17/1` once it
  is active. It does not check Wi-Fi state, the Wi-Fi "Auto" setting or the battery. VERIFIED.
  Whether the watch's Wi-Fi Direct manager can come up with Wi-Fi off or in "Auto" mode is not
  known: the real log had Wi-Fi on. To be checked on the watch.
- **Gallery (`w-gallery-consumer`):** tries Wi-Fi Direct only when the phone's gallery service
  version is above 2.0 (Watch Bridge offers 2.1) and the pictures being sent total at least
  200 KiB (0x32000 bytes); smaller ones go over Bluetooth straight away. VERIFIED. If Wi-Fi Direct
  fails (any error, or the 60 s timeout) it sends over Bluetooth.
- **Music (`music-transfer-service`):** never asks. Music over Wi-Fi Direct is started by the
  phone with `6/17/1` (Samsung's music sender does, before each batch). VERIFIED from its imports.
- App installs and other users: not examined.

## 4. The TCP link: a second SAP link

- **The watch listens, the phone connects.** Once the group is up, weconn asks sapd for a TCP
  bearer `"<watch ip>,8230,1,<phone ip>"`; `tcp.so` binds the watch's own Wi-Fi Direct IP,
  **port 8230**, and accepts **one** connection, from any address. Then the watch sends `6/20/4`.
  The phone (Samsung Accessory Service) connects to `<watch ip>:8230` (`SAWifiSelector:475`,
  `SAFrameworkUtils.DEFAULT_OUT_PORT = 8230`) with a 30 s timeout. VERIFIED both sides. The
  phone's own TCP server code is unused.
- **Framing:** the same as on Bluetooth RFCOMM: a 2-byte big-endian length, with a CRC-16 of the
  length and of the payload when CRC is on (version 513 or `clMode` 1). No TLS, no extra header.
  The watch feeds TCP bytes to the same frame parser as Bluetooth. VERIFIED both sides.
- **A new SAP device:** the phone treats it as a separate accessory (`SAWifiAccessory`, transport
  type 1) and runs everything again: peer description, WSM, capability exchange, service
  discovery (Accessory Service `q0.i`, `I/g`). The watch treats it as a new device (transport 4)
  in the server role, waiting for the phone's peer description. VERIFIED (phone), INFERRED that the
  watch runs WSM on it too (it has no transport check before WSM, but the call path for TCP was not
  traced). The WSM identities are the same as on Bluetooth (unique ids, protocol 770 and later),
  but each link has its own login and session keys.
- **One difference:** the watch reports transport-layer mode 0 on TCP (2 on every other
  transport) in its peer description. INFERRED: no SAP-level acknowledgement layer on TCP.
- **Peers:** each side then sees a second peer agent for the other. On the watch it carries
  connection type "TCPIP(WFD)" (bit 0x04); on the phone, transport type 1. The gallery picks that
  peer and opens its service connection over TCP; so the phone must offer its services
  (`/app/gallery/receiver` and `/system/filetransfer` for pictures) on the TCP link as well.
  VERIFIED (watch gallery `connectToPeer`), INFERRED for the phone's part.

## 5. File transfer on Wi-Fi

SAFT ([docs/services/filetransfer/SAFT-WIRE.md](../services/filetransfer/SAFT-WIRE.md)) is unchanged: the
same JSON control messages on channel 100 and `[0x01][bytes]` data on channel 101, on the TCP
link's own SAP sessions. Only the sender's numbers change (`FileTransferUtil`), VERIFIED:

| | Wi-Fi | Bluetooth |
|---|---|---|
| Data per chunk | 61,608 bytes | 32,767 bytes |
| Pause between chunks | 20 ms | 180 ms |
| Control and setup timeout | 30 s | 10 s |

SAFT does not pick the transport itself: it follows the peer agent the app connected to. The
watch's gallery pauses for 1 s after every 5 MiB sent. VERIFIED.

## 6. Sequences

Picture from the watch (watch-initiated), Samsung phone:

```
Watch gallery / weconn / sapd                       Phone (HostManager / Accessory Service)
 Wi-Fi Direct on: GO intent 1, auto-accept, listen
 -- 6/17/1 (bcmservice, Bluetooth) --------------->
 <------------------------------- 6/17/2 (ignored)  discoverPeers; find the watch's 6/2 MAC
 <====== Wi-Fi Direct connect: phone group owner, PBC, intent 15 ======>
 bind <watch ip>:8230, listen
 -- 6/20/4 "<watch ip>" -------------------------->  (ignored on Samsung phones)
 <------------------------------------------ 6/3/1  (Samsung phones)
 -- 6/3/2 "<watch ip>" --------------------------->
 <================== TCP connect to <watch ip>:8230 ==================
 <== SAP over TCP: peer description, WSM, capabilities, service discovery ==>
 gallery: peer with TCPIP(WFD) -> service connection -> SAFT over TCP
 queue empty: -- 6/18/1 -------------------------->
 <------------------------------------------ 6/18/2
 Wi-Fi Direct disconnect and off; TCP bearer closed
```

Phone sending music: the phone sends `6/17/1` first; the watch switches Wi-Fi Direct on, listens
and answers `6/17/2`; from there it is the same, with the phone's sender finding the watch's
Wi-Fi peer agent and sending to it. Samsung's senders tear down when done (the gallery 2 s after
the last file) with `6/18/1`.

## 7. Timeouts, failure and teardown

- Watch: 60 s from its `6/17/1` to a connected TCP SAP link, then it reports a timeout (-110) and
  the gallery uses Bluetooth. VERIFIED, and seen on the real watch.
- Phone (Samsung): 40 s for the whole connect, one retry after a `6/19` cancel, up to 3 TCP
  connect retries; 20 s to disconnect, then `removeGroup`. VERIFIED.
- Teardown is driven by the apps' references; there is no idle timer on either side. The side
  that asks sends `6/18/1`; the other answers `6/18/2` when nothing of its own still uses the link,
  else `6/18/3`. The watch also tears down when the Wi-Fi Direct link drops (disconnect or group
  removed). VERIFIED.
- **A drop during a transfer is not resumed.** The watch's gallery cancels the current send and
  falls back to its Bluetooth peer; Samsung's SAFT reports an error and leaves any retry to the
  app. VERIFIED.

## 8. What a phone app outside Samsung's would need

All of it can be done with public Android API, INFERRED unless stated:
- `NEARBY_WIFI_DEVICES` (Android 13 and later; location before), Wi-Fi on, and
  `WifiP2pManager` `discoverPeers`, `connect` (PBC, intent 15), `requestGroupInfo`, `removeGroup`.
- A TCP client to `<watch ip>:8230` (from `6/20/4`, or by asking `6/3/1`), carrying Watch Bridge's
  existing SAP stack as a second connection: peer description, WSM (Watch Bridge's own), service
  discovery and SAFT, with the Wi-Fi chunk sizes.
- Answers to `6/17/1` (`6/17/2`), `6/18/1` and `6/19/1`, and its own `6/17/1` and `6/18/1` when it
  sends files.
- The phone's Wi-Fi Direct MAC in `6/2/2` can't be read by an ordinary app (Android
  gives it a fixed placeholder). Samsung's app doesn't read it either: it works it out from the
  phone's Wi-Fi MAC (`WifiManager.getConnectionInfo().getMacAddress()`, which only a privileged app
  gets) by setting bit 0x02 of the first byte and flipping bit 0x80 of the fifth (DB:1030-1062), VERIFIED.
  With Wi-Fi Direct MAC randomization on newer Android the guess may be wrong even there
  (INFERRED). **The watch needs some value, though**, and the fixed placeholder is enough: see
  §9, first and second tests.

## 9. Watch Bridge's implementation (works for pictures from the watch)

Off by default: Settings, Files, "Use Wi-Fi Direct for big transfers", which asks for the
nearby-devices permission (`NEARBY_WIFI_DEVICES`, declared `neverForLocation`).

- **When it says yes.** Watch Bridge answers the watch's `6/17/1` with `6/17/2` only when the
  setting is on, the phone has Wi-Fi Direct, the permission is granted, the phone's Wi-Fi is on and
  the watch has sent its Wi-Fi Direct MAC (`6/2/2`, asked in the opening requests). Otherwise
  `6/17/3`, and the watch uses Bluetooth at once.
- **Only around a transfer.** Nothing runs between transfers: no discovery, no group, no socket.
  The phone opens no port (the watch listens; the phone is the TCP client). The link is set up
  when the watch asks (`6/17/1`) or when the phone is about to send photos or music of 2 MB or
  more, and torn down (`6/18/1`, close the socket, `removeGroup`, stop discovery) when the phone's
  batch is done, when the watch sends `6/18/1`, when the Bluetooth link drops, when the group or
  the TCP link fails, and after 30 to 60 s with no transfer running. The setup gives up after 40 s
  (Samsung's limit) and the batch goes over Bluetooth.
- **One transfer path.** The TCP link is a second `SapConnection` with only the file services
  (`/system/filetransfer`, the gallery's two and music transfer), logged in with WSM like the
  Bluetooth one. Messages on it go through the same handlers as on Bluetooth and are answered on
  the link they came on. `SaftHub` keeps one pair of SAFT engines per link (`WatchLink`:
  `BluetoothLink`, `WifiDirectLink`, each with its SAFT settings: §5) and sends on the most
  preferred link that offers the service.
- Classes: `WifiDirect` (when, setup and teardown), `WifiP2pGroup` (Android's `WifiP2pManager`),
  `WifiDirectLink` (TCP to port 8230 and SAP on it), `FeatureExchange.P2pListener` (the watch's
  `6/x` records as events).
- **The phone's MAC.** Before saying yes to the watch's `6/17/1`, and before its own `6/17/1`,
  the phone sends `6/2/2` unasked: its Wi-Fi Direct address if Android gives it
  (`requestDeviceInfo`; most apps get an anonymised value), else that placeholder.
- **Watch logs.** The watch sends its log zip over Wi-Fi Direct on its host-manager service,
  not on `/system/filetransfer`, and gives up without trying Bluetooth if the link has no host
  manager. While logs are on their way the link also offers host manager, for file transfer only
  (its other messages are dropped), and stays up for 120 s after the watch answers.
  If Wi-Fi Direct then fails, the next try goes over Bluetooth.
- **Not done:** `6/19/1` cancel.
- **Not tried yet with a watch:** the phone's own `6/17/1`, for photos and music of 2 MB or more
  sent to the watch.

**First test with a Galaxy Watch3 (0.0.11, "Copy to phone"), from the watch's log.** The watch
asked, the phone said yes, found the watch in 5 s and formed the group in 15 s; the watch got its
address from the phone and sent `6/20/4`; the TCP link, WSM and service discovery worked (the
watch's gallery saw Watch Bridge's agents with connection type "TCPIP(WFD)"). But weconn could not
tie the new link to the phone: `mod_p2p` `__is_device_matched_to` exited on
`!(device && ip_address)` and the manager logged "can't found device", so the gallery never left
its "waiting callback" state and sent over Bluetooth after its 60 s timeout. The value it was
missing is the phone's identifier on the Wi-Fi Direct bearer
(`wc_sap_consumer_get_device_remote_id(4)` → `wc_bearer_get_identifier`, VERIFIED). That this
identifier is the MAC the phone sent in `6/2/2` is INFERRED: `mod_p2p` sets the phone's device MAC
only there (`wc_device_set_mac_address`, VERIFIED), the matcher compares a device's MAC
(`wc_device_get_mac_address`, VERIFIED), and Watch Bridge had never sent one.

**Second test (0.0.13, "Copy to phone" of one picture), watch log: it works.** The phone sent
`6/2/2` (the placeholder) with its `6/17/2`; the watch's `__is_device_matched_to` now got that
value, its gallery saw the link (`bUsingWFD=1`, `SendFile ... Channel=WFD`) and sent the picture
over it, then asked `6/18/1` and the phone agreed (`6/18/2`). Timings: request to the watch
seeing the phone 5.3 s, group 6.3 s, link usable 8.0 s, file sent 0.8 s later; about 10 s in all,
against 61 s before. A second try a few minutes later took 12 s (link usable at 9.8 s, file
1.3 s). So the placeholder MAC is enough (VERIFIED). For one small picture Bluetooth
is still quicker once it starts (3 s for 359 KB in the first test); the watch alone decides when
to ask (§3), without telling the phone the size.

**Third test (0.0.25, Watch logs), phone log: it works.** 0.0.24 had offered only the file services,
so the watch asked for Wi-Fi Direct, got the link, never sent the zip on it and never fell back to
Bluetooth; the phone closed the unused link after 30 s. With host manager on the link, the
watch answered the request after 51 s, the link was up 10 s later, the watch connected host
manager on it at once and sent 6.4 MB in 5.0 s (about 1.3 MB/s), then ended the link. With 0.0.26
one try formed no group (the phone saw the watch and connected, nothing followed): the phone gave
up at 40 s, the watch at 60 s, and the watch then sent the zip over Bluetooth (FINDINGS §75).

## Open questions

1. Does the watch use Wi-Fi Direct with its Wi-Fi off or in "Auto" mode, and does its Wi-Fi
   Direct manager switch the radio on by itself?
2. Answered (0.0.11 and 0.0.13, phone log): WSM runs on the TCP link ("WSM auth complete"), and
   the watch's peer description there gives protocol 1025 with CRC on and a 2-byte length, as on
   Bluetooth; only `tl` differs (0 on TCP, 2 on Bluetooth). Its layout varied: one link used the
   classic layout and a later one the 3.3 layout, and Watch Bridge read both.
3. Answered (0.0.11, both logs): yes, Android's group owner gave the watch an address, and the
   watch reported it in `6/20/4`.
4. Answered (0.0.11 and 0.0.13, a Xiaomi phone on Android 17 with ordinary Wi-Fi on): no, a
   plain socket reached the watch without binding to the Wi-Fi Direct network.
5. App installs and other watch users of Wi-Fi Direct were not examined.
