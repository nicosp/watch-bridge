# SAP service: Web proxy (`/system/webproxy`)

Phone role: **PROVIDER**. The watch (consumer) connects to us. Channels **501** (watch to phone) and **502** (phone to watch). Service version **2.1**.
Implementation: `com.samsung.accessory.sawebproxy.service.SAWebProxyProvider` (extends `SAAgentV2`), in the **Accessory Service** app (`com.samsung.accessory.apk`), not in the Watch3 plugin.

All citations are relative to the jadx output root
`.../scratchpad/re/accessory-src/sources/com/samsung/`. Abbreviations:

| Tag | File |
|---|---|
| `Prov` | `accessory/sawebproxy/service/SAWebProxyProvider.java` |
| `CM` | `accessory/sawebproxy/SAWebProxyConnectionManager.java` |
| `Cli` | `accessory/sawebproxy/SAWebProxyClient.java` |
| `Req` | `accessory/sawebproxy/SAWebProxyRequestMessage.java` |
| `Rsp` | `accessory/sawebproxy/SAWebProxyResponseMessage.java` |
| `RL` | `accessory/sawebproxy/SAWebProxyRequestLine.java` |
| `Cfg` | `accessory/sawebproxy/SAWebProxyConfig.java` |
| `Sel` | `accessory/sawebproxy/SAWebProxySelector.java` |
| `Def` | `android/sdk/accessory/SADefaultServices.java` |
| `FTU` | `accessory/safiletransfer/FileTransferUtil.java` |
| `sapd` | `https://git.javispedro.com/cgit/sapd.git/plain/agents/webproxyconn.cc` (open-source Linux SAP daemon, consulted read-only, not authoritative) |

Only the **phone** side is decompiled. Anything about what the Tizen side sends is inferred from what the phone side accepts, and is marked UNKNOWN where it matters.

Watch side (added 2026-12-14): on the Watch3 (firmware R850XXU1DWK2) the consumer is the daemon `/usr/sbin/web-proxyd` (package `web-proxy-1.0.12`, log tag `WPROXY`, sources `w-proxy-consumer.c`, `http-server.c`, `net-device.c`, `host.c`, `util.c`, `protocol/sap.c`, `protocol/bap.c`). It is a local HTTP proxy that the watch's apps connect to, and it relays each client connection as one transaction. It listens on local ports 8080 and 8081 (§3.6) and, when active, configures the watch's proxy as `192.168.153.100:8080`. It can run over SAP or, if available, BAP (it switches its default to BAP when that connects). Points answered from it say so in place; they are read from the stripped binary's strings, symbols and Thumb-2 disassembly, not from any Samsung source.

---

## 1. Service description, channels, framing

### 1.1 Service record

- `Def:26`: `new SAFrameworkServiceDescription("SASystemProviders", null, new ArrayList(hashSet), 3, 0, null, "/system/webproxy", "2.1", ..., "com.samsung.accessory.sawebproxy.service.SAWebProxyProvider")`
- Channels (`Def:24-25`): `new SAFrameworkServiceChannelDescription(FileTransferUtil.MSG_FT_SETUP_RSP, 0, 0, 5, 0)` and `(FileTransferUtil.MSG_FT_COMPLETE_REQ, 0, 0, 5, 0)`. The constants are reused only as numbers: `MSG_FT_SETUP_RSP = 501` (`FTU:123`) and `MSG_FT_COMPLETE_REQ = 502` (`FTU:117`).
- QoS: `docs/services/SAP-REGISTRY.md` line 35 (from the decoded XML) gives reliability **enable** and rate/priority **low/low**. The meaning of the `(…, 0, 0, 5, 0)` channel-descriptor integers is not decoded here (UNKNOWN), but they match the registry.
- Connection accept: `SAWebProxyProvider` does not override `onServiceConnectionRequested`, so the SDK default applies: `acceptServiceConnectionRequest(sAPeerAgent);` (`android/sdk/accessory/SAAgentV2.java:1583`). No authentication or consent step is involved.
- `Prov:25`: `private static final int CHANNEL_ID = 502;`

### 1.2 Channel direction

- Phone to watch: always channel 502, plain `send()` with no `secureSend()`: `send(502, bArr);` (`Prov:53`).
- Watch to phone: `onReceive(int i2, byte[] bArr)` **ignores the channel number** and passes the bytes to `processMessage(bArr)` (`Prov:70-78`).
- sapd uses the same split: `_in(conn->getSocket(501)), _out(conn->getSocket(502))` (`sapd`). Conclusion: the watch sends on **501** and the phone sends on **502**. Our implementation should accept requests on either channel and always send on 502.

### 1.3 Per-accessory state

- There is one `SAWebProxyConnectionManager` per accessory id: `this.mConnectionMap.put(Long.valueOf(sASocket.getConnectedPeerAgent().getAccessoryId()), new SAConnectionMap(...))` (`Prov:180`).
- On `onServiceConnectionLost`, the manager is shut down, which closes every TCP socket. The agent is released when no connections remain (`Prov:88-105`).

### 1.4 Message framing (both directions)

There is an 8-byte binary header followed by the payload. Byte order is **big-endian**.

| Off | Size | Field | Notes |
|---|---|---|---|
| 0 | u8 | main command | always `1` = `WPROXY_MSG_MAIN_HTTP_MESSAGE_TRANSFER` (`Cfg:31`) |
| 1 | u8 | sub command | `1` = `SEND_HTTP_REQUEST`, `2` = `SEND_HTTP_REQUEST_MOBILE_DATA` (`Cfg:33-34`) |
| 2 | u8 | type | `1` REQUEST, `2` RESPONSE_OK, `3` RESPONSE_NOK, `4` NOTIFICATION (`Cfg:35-38`) |
| 3 | u8 | transaction id | connection id, 0..255 |
| 4 | u32 BE | payload length | |
| 8 | n | payload | |

- Decode: `this.mMainCommand = bArr[0]; this.mSubCommand = bArr[1]; this.mTypeOfCommand = bArr[2]; this.mTransactionID = bArr[3]; this.mDataLength = SAWebProxyConfig.bytesToInt(bArr[4], bArr[5], bArr[6], bArr[7]);` (`Req:61-65`). A message shorter than 8 bytes is rejected with `"Invalid Http Request.. insufficient header!"` (`Req:58-59`).
- `bytesToInt` is `(b2 << 24) | (b3 << 16) | (b4 << 8) | b5`, which is big-endian (`Cfg:54-55`). `intToBytes` is `{(byte)(i2 >>> 24), (byte)(i2 >>> 16), (byte)(i2 >>> 8), (byte) i2}` (`Cfg:58-59`).
- Encode: header bytes 0..3, then `System.arraycopy(SAWebProxyConfig.intToBytes(this.mDataLength), 0, this.mData.getBuffer(), 4, 4);` (`Rsp:26-30`).
- The phone **does not trust the inbound length field**. It forwards everything after byte 8: `ByteBuffer.wrap(bArr, 8, bArr.length - 8)` (`Req:30`). The length is only checked for `> 0` (`Req:70`).
- The transaction id is a Java signed `byte`, kept in an `Integer` map key (`CM:253`, `CM:301`) and cast back with `(byte) i2` (`Rsp:22`). It round-trips correctly, so treat it as an opaque u8.
- Classification (`Req:127-141`):
  - `isHttpRequest`: `mMainCommand == 1 && (sub == 1 || sub == 2) && mTypeOfCommand == 1`
  - `isNotification`: `mMainCommand == 1 && mSubCommand == 1 && mTypeOfCommand == 4`
  - `isMobileDataRequested`: `mSubCommand == 2`

---

## 2. Messages

| # | Dir | main/sub/type | Payload | Meaning |
|---|---|---|---|---|
| M1 | W→P | 1 / 1 or 2 / 1 | raw HTTP bytes | Request data for transaction `tid`. The first message of a tid opens the TCP connection. Sub `2` asks the phone to use cellular data (see §3.6). |
| M2 | W→P | 1 / 1 / 4 | `0x01` | The watch closes transaction `tid`: `getDataLength() == 1 && getDataByte() == 1` then `removeClient(..., true)` (`CM:336-338`). |
| M3 | P→W | 1 / 1 / 2 | raw bytes | Upstream data for `tid`, or the synthesized `HTTP/1.1 200 Connection established\r\n\r\n` for CONNECT. |
| M4 | P→W | 1 / 1 / 4 | `0x01` (`WPROXY_FIN_MESSAGE = {1}`, `Cfg:29`) | The phone closed `tid`: EOF, error, connect failure, no network, or watch-requested close. |

Notes:

- **Every phone-originated message has sub command 1**, even when the request used sub 2: `this.mMainCommand = (byte) 1; this.mSubCommand = (byte) 1;` (`Rsp:19-20`).
- The type comes from `this.mTypeOfCommand = z2 ? (byte) 4 : z3 ? (byte) 3 : (byte) 2;` (`Rsp:21`). Every error path calls the constructor with `z2 = true`, for example `new SAWebProxyResponseMessage(tid, true, true, WPROXY_FIN_MESSAGE)` (`CM:289`, `CM:294`, `CM:154`). Those messages therefore come out as **type 4, not 3**. Type 3 (`RESPONSE_NOK`) is never emitted. There is also no HTTP error body: `sendErrorToClient(msg, 400, "Bad Request")` ignores its code and string arguments and sends only the FIN (`CM:228-233`). `HTTP_RESPONSE_HEADER_FORMAT` (`Cfg:19`) is never referenced.
- sapd signals close with an **empty** payload (`msg.payload.clear(); // Empty payload signals disconnection`). Samsung sends `0x01` and only accepts exactly `len==1 && byte==1` (`CM:336`), logging anything else as an unknown notification (`CM:341`). **Send `0x01`.** Being lenient on receive (also accepting an empty payload) does no harm.
- Unknown main/sub/type: the phone sends a FIN for that tid (`CM:413-414`). A header parse failure is only logged and gets no reply (`CM:415-416`).

---

## 3. Flow

### 3.1 The watch is an HTTP proxy client

The watch behaves like a browser that talks to an HTTP proxy. The payload of the first M1 of a transaction is a normal **proxy-form HTTP/1.x request**, and the phone parses its request line:

- The request line is read up to the first CR (`RL:72-81`), then `this.mRequestLine.split(" ", 3)`. There must be 3 parts (`RL:31-37`).
- Allowed methods: `GET POST CONNECT OPTIONS HEAD PUT DELETE TRACE` (`Cfg:44-51`). Any other method throws `"Invalid request method:"` (`RL:89-90`).
- The version must start with `"HTTP/"` (`RL:52`).
- **CONNECT host:port** (`RL:95-109`): `str2.split(":", 2)` gives the host and an integer port. A missing port is a bad request. This is the HTTPS path, with `mScheme = "https"` (`RL:87`).
- **Absolute URI** for any other method: `URL url = new URL(str2); this.mAbsolutePath = url.getFile(); this.mHost = url.getHost(); this.mPort = url.getPort() == -1 ? url.getDefaultPort() : url.getPort();` (`RL:112-115`). An origin-form path (`GET /x HTTP/1.1`) would fail `new URL()`, so **the watch always sends absolute-form**.
- Chunked detection is a lowercase substring check on the rest of the message: `str.contains("transfer-encoding") && str.contains("chunked")` (`RL:66`).

### 3.2 Plain HTTP (non-CONNECT)

1. M1 arrives with a new tid. `handleHttpRequest` (`CM:251-329`) checks network availability (§3.5), creates `SAWebProxyClient`, stores it under the tid, and calls `connect(network)`.
2. `connect` (`Cli:171-262`) opens a **non-blocking NIO `SocketChannel`** to `host:port` from the request line (or to the system proxy, §3.4) and registers for OP_CONNECT, then OP_READ.
3. `onConnected` (`Cli:90-121`) allocates the read buffer and **flushes the queued request**.
4. The request is rewritten from absolute-form to origin-form. The request line becomes `METHOD + " " + url.getFile() + " " + VERSION` (`RL:46`), and `changeToAbsoluteURL()` swaps it in as `mDataParts[0]` (`Req:43-54`). `mDataParts[1]` is the original bytes starting at the CR of the request line (`RL:80`, `Req:40`), so **all headers and the body are forwarded verbatim**: `Host`, `Proxy-Connection`, `Connection`, cookies, and so on. The phone does **not** add or strip any header.
5. Responses are **not parsed**. Each socket read of up to N bytes becomes one M3. In `read()` (`Cli:339-448`, partly decompiled) the buffer is cleared, `int r4 = mChannel.read(mBuffer)`, then `new SAWebProxyResponseMessage(mClientId, false, false)` + `setPayload(mBuffer, r4)` + `onEvent(2, …)`. A read of `< 0` (EOF) or an IOException leads to `shutDown(true, true)`, which sends M4.
6. N = **30720** bytes on Bluetooth and **61609** on Wi-Fi: `MAX_CLIENT_RX_DATA_SIZE_BT = 30720`, `MAX_CLIENT_RX_DATA_SIZE_WIFI = 61609` (`Cfg:20-21`), used in `onConnected` (`Cli:94-103`). With any other transport type the buffer is never allocated and the transaction hangs, because `"Invalid Transport type recieved!! Returning!!"` returns early (`Cli:99-100`).

Quirk: for a non-CONNECT, non-proxied, non-chunked transaction, **every** M1 for that tid is re-parsed as a new HTTP request (`Req:28-41`, called from `getData` `Req:69-80`).

- A follow-on M1 that does not start with a valid request line throws. The exception is caught and printed, `getData` returns null, and `sendMessageInternal` logs "No message to write" (`Cli:146-149`), so the data is **dropped**.
- In practice this means a keep-alive follow-up request on the same tid works, but a large non-chunked body split across several SAP messages would be lost. Whether the watch ever does this is UNKNOWN.

**Our implementation should be more tolerant.** Rewrite the request line only when a message starts with a valid request line, and otherwise forward the bytes raw.

### 3.3 HTTPS: CONNECT tunnel (TLS passthrough)

1. M1 contains `CONNECT host:port HTTP/1.1\r\n...\r\n\r\n`. `fetchConnectionDetails` sets `mIsSecure = true` (`Cli:70-71`).
2. After the TCP connect, with no upstream proxy, the phone **discards the CONNECT request** (`this.mPendingMessages.clear();`) and sends M3 with the payload `"HTTP/1.1 200 Connection established\r\n\r\n"` (`Cli:105-113`, `Cfg:26`). The constructor arguments `(…, false, false, …)` give type 2.
3. From then on, M1 payloads are opaque TLS bytes written unchanged (`getData(true, …)` skips parsing, `Req:31-34`, `Req:82-83`), and socket reads go back as M3. **TLS terminates on the watch.** The phone never sees plaintext and needs no certificates.
4. Closing works as in §3.2.

No port restriction exists. CONNECT to any port is honored.

### 3.4 Upstream proxy (phone system proxy)

- `this.mProxySelector = ProxySelector.getDefault();` (`Cli:60`). `resolveProxy()` builds `new URI(scheme, "", host, port, "", "", "")` and selects the first non-DIRECT proxy (`Cli:123-137`).
- If one is found, `mIsViaProxy = true` and the socket goes to the proxy host:port (`Cli:195-200`). The **original request is forwarded unchanged**: absolute-form, and for CONNECT the CONNECT itself (`Cli:105`: `if (!this.mIsSecure || this.mIsViaProxy) { flushPendingMessage(); return; }`). The upstream proxy's own `200` is then relayed.
- No proxy authentication is added. Any `Proxy-Authorization` would have to come from the watch. Answered 2026-12-14 from the Watch3 firmware R850XXU1DWK2 (`web-proxyd`, package `web-proxy-1.0.12`, `http-server.c`): the daemon never adds proxy authentication and has no `Proxy-Authorization` handling of its own; it forwards the local app's request bytes verbatim, so the header would appear only if a watch app set it. None was seen in any real watch log. VERIFIED (daemon), INFERRED (apps).

### 3.5 Network checks and errors

| Condition | Phone action | Cite |
|---|---|---|
| Selector thread cannot start | M4 FIN | `CM:278-281` |
| `getActiveNetworkInfo() == null` (no internet) | M4 FIN, no client created | `CM:286-290` |
| Sub 2 with no SIM or mobile data disabled | M4 FIN | `CM:292-295` |
| Bad request line (in `connect`) | `shutDown(true,true)`, M4 | `Cli:258-260` |
| `UnresolvedAddressException`, connect IOException, `finishConnect` false or error | M4 | `Cli:235-256`, `Cli:264-279` |
| Write failure to the socket | M4 | `Cli:163-166` |
| Upstream EOF or read error | M4 | `Cli:339-448` |
| Watch M2 close | Socket closed, **no** M4 back (`shutDown(false,false)`) | `CM:214-216` |
| SAP connection lost, low memory | All sockets closed | `Prov:88-105`, `Prov:149-163` |

On close, `shutDown(z2, z3)` (`Cli:494-521`) closes the channel and, if `z2`, sends a FIN. When `z3` is set, the transaction is also removed from the map (`CM:362-366`).

### 3.6 Mobile data (sub command 2)

- The client is added to `mMobileDataTransactions` (`CM:302-304`).
  - If a cellular `Network` is already held, the client is connected over it, with `network.bindSocket(...)` and `network.getByName(host)` (`Cli:214-216`).
  - If the phone is on Wi-Fi (`activeNetworkInfo.getType() == 1`), it requests cellular with `new NetworkRequest.Builder().addTransportType(0).addCapability(12).build()` (TRANSPORT_CELLULAR, NET_CAPABILITY_INTERNET) and starts a **10 s timer** (`NETWORK_CONNECT_TIMEOUT = 10000`, `CM:31`, `CM:315-322`, `CM:236-240`).
  - On timeout or `onLost`, every pending mobile-data tid gets an M4 (`CM:72-79`, `CM:113-126`, `CM:151-157`).
- The cellular network is released **1000 ms** after the last mobile-data transaction ends (`CM:32`, `CM:160-175`).
- If the phone is already on cellular (not Wi-Fi), sub 2 is handled exactly like sub 1 (`CM:315` falls through to `connect(null)`).
- When and why the watch chooses sub 2: answered 2026-12-14 from the Watch3 firmware R850XXU1DWK2 (`web-proxyd`, `http_server_init` and `_incoming_callback`, VERIFIED in the decompiled code). `web-proxyd` listens on two local proxy ports, 8080 and 8081; a client that connects to **8081 gets sub 2**, every other client sub 1. All 74 connections in the real watch's logs (2026-12-10 to 12-11) came in on 8080, so sub 1. Which watch apps use port 8081 is UNKNOWN. The watch's close notification is always sub 1 (see §7).

### 3.7 Special host

`if (SAWebProxyConfig.PRE_HIPRI_REQUEST.equalsIgnoreCase(host)) { "Skip connecting to the requested url."; return; }` (`Cli:207-210`), where `PRE_HIPRI_REQUEST = "com.samsung.accessory.sawebproxy"` (`Cfg:23`).

- A request whose host is this literal string opens nothing, and the transaction just sits there. Presumably the watch uses it to pre-warm the cellular request with sub 2. (2026-12-14: the Watch3's `web-proxyd`, firmware R850XXU1DWK2, contains no such string, so the daemon itself never sends it; it would have to come from an app through the proxy. Not seen in any real watch log. INFERRED: a Watch3 does not use it.)
- **Our implementation:** create no socket and send nothing, then wait for M2.

### 3.8 Concurrency, ordering, timeouts

- **Concurrency:** many transactions at once, keyed by tid (`CM:34`, `CM:253-257`, `CM:301`), multiplexed on the one SAP channel. All sockets share one read selector thread and one write selector thread (`CM:259-276`, `Sel:21-37`). The theoretical limit is 256 per watch, since the tid is u8.
- **Ordering:** writes to a tid queue in `mPendingMessages` while the connect is pending or a previous write is partial. They are flushed in order on OP_WRITE (`Cli:451-492`, `Cli:282-303`).
- **Timeouts:**
  - No idle or connect timeout exists in practice. `setSoTimeout(70000)` (`Cli:206`) has no effect on a non-blocking NIO channel.
  - DNS resolution is implicit and blocking, inside `SocketChannel.connect(new InetSocketAddress(host, port))` (`Cli:212`), on the SAP receive path.
  - The only explicit timer is the 10 s cellular request.
- **Keep-alive** is whatever the watch's headers say. The phone closes only on upstream EOF or error.

### 3.9 Samsung-server dependencies

None. There is no URL allow-list, no Samsung endpoint, no auth token and no account check anywhere in `sawebproxy/`. Hosts come only from the watch's request line.

---

## 4. Implementing it in a third-party Android app

1. Register `/system/webproxy` as provider (version 2.1, reliable, low/low) in our SAP service table and **accept** the incoming service connection. (Watch Bridge advertises channel 502, on which it sends; the watch opens its connection with both 501 and 502, and payloads arriving on either reach the proxy.)
2. On each received payload:
   - If shorter than 8 bytes, ignore it.
   - Parse `main, sub, type, tid, len(BE)`.
   - If `type == 4` and the payload is `0x01` (or empty): close the socket for `tid`, remove it, and send nothing.
   - If `type == 1` and `sub` is 1 or 2: if `tid` is known, write the payload to that socket in order. Otherwise start a new transaction.
   - Anything else: send FIN for `tid`.
3. New transaction:
   - Parse the first line of the payload (ASCII up to CRLF).
   - **CONNECT `host:port`**: open a TCP socket and apply the security checks (§6). On success, send `[1,1,2,tid, len] + "HTTP/1.1 200 Connection established\r\n\r\n"` and drop the rest of that first payload. Then pipe bytes both ways.
   - **Other methods with an absolute `http://` URL**: open TCP to host:port (default 80), rewrite the request line to origin-form (`METHOD path?query VERSION`), and forward the rest verbatim. Removing `Proxy-Connection` and `Proxy-Authorization` is a harmless improvement but not required.
   - Optionally honor the platform `ProxySelector` / `ConnectivityManager.getDefaultProxy()` as Samsung does.
4. Upstream to watch: for every read of `n > 0` bytes, with **n ≤ 30720** (use the BT limit everywhere unless we know we are on Wi-Fi), send `[1,1,2,tid] + u32be(n) + bytes` on **channel 502** with `send()` (not `secureSend()`). On EOF or error, send `[1,1,4,tid,0,0,0,1,0x01]` and clean up.
5. Failures (DNS, refused, blocked by policy, no network): send the same FIN. For a friendlier result on plain HTTP, we *could* send an M3 containing `HTTP/1.1 502 Bad Gateway\r\nContent-Length: 0\r\n\r\n` before the FIN. Samsung does not do this, and the watch's handling of it is UNKNOWN, so treat it as optional.
6. Plumbing:
   - Use plain `java.net.Socket` with a thread per transaction, or `java.nio` with a Selector. No Google or Samsung APIs are needed.
   - `HttpURLConnection` is **not** suitable, because the proxy has to be byte-transparent (CONNECT tunnels, arbitrary headers, streaming).
   - Do DNS with `InetAddress.getAllByName` **off** the SAP receive thread.
   - Permissions: `INTERNET` and `ACCESS_NETWORK_STATE`. Add `CHANGE_NETWORK_STATE` (a normal permission) for sub 2 via `ConnectivityManager.requestNetwork(TRANSPORT_CELLULAR + NET_CAPABILITY_INTERNET)`. Reading `Settings.Global "mobile_data"` and SIM state as Samsung does is optional.
   - Add sensible timeouts that Samsung lacks: connect about 15 s, idle about 120 s. Send a FIN on timeout.
   - Cap concurrent transactions (for example 32) and apply SAP back-pressure: stop reading from a socket while the SAP send queue is full.

## 5. Minimum useful set

- Framing as in §1.4, sending on 502 and receiving on any channel.
- M1 new transaction with **CONNECT** (most watch traffic is likely HTTPS, UNKNOWN), plus absolute-URL plain HTTP with request-line rewrite.
- M3 data relay in both directions, chunked to ≤ 30720 bytes.
- M4 FIN on any close or error, and M2 handling.
- Treat sub 2 the same as sub 1 (just use the default network).
- Skip: upstream-proxy support, the cellular switch, and the special host (just do nothing for it).

## 6. Security considerations

Samsung's implementation is an **unrestricted open proxy** for anything that can talk on the SAP channel: any host, any port, any IP literal, including `127.0.0.1` and the LAN (`RL:95-115`, `Cli:211-217`; no checks exist). Our version must restrict it:

1. **Destination filtering after DNS resolution**, on every resolved address before connecting. This also defeats DNS rebinding: connect to the checked `InetAddress`, not the hostname. Deny:
   - loopback (`127.0.0.0/8`, `::1`)
   - unspecified (`0.0.0.0`, `::`)
   - link-local (`169.254.0.0/16`, `fe80::/10`)
   - RFC1918 (`10/8`, `172.16/12`, `192.168/16`) and CGNAT `100.64/10`
   - ULA `fc00::/7`
   - multicast and broadcast
   - IPv4-mapped and IPv4-compatible forms of all of these

   `InetAddress.isAnyLocalAddress/isLoopbackAddress/isLinkLocalAddress/isSiteLocalAddress/isMulticastAddress` cover most of it. Add explicit checks for CGNAT and ULA. This protects services on the phone itself (ADB-over-network, local web servers, our own app's sockets) and the home LAN (routers, NAS, printers).
2. **Ports:** allow 80 and 443 by default (maybe 8080 and 8443). Make "allow all ports" an explicit user opt-in.
3. **Only accept the service from the bonded, authenticated watch.** The SAP connection comes over our own authenticated link, so do not expose this on any other transport, and never open a listening TCP socket on the phone.
4. **Methods:** reject `TRACE` (the Samsung list includes it, `Cfg:51`) and anything not in the list.
5. **Resource limits:** maximum concurrent tids, connect and idle timeouts, a per-transaction byte cap if desired, and a user-visible on/off toggle plus a traffic counter. Note that `CHANGE_NETWORK_STATE` / cellular use costs the user money.
6. **Privacy:** we see plaintext for `http://` requests only. Do not log payloads or full URLs by default (Samsung logs only lengths and tids). Never attempt TLS interception.
7. **No Samsung dependencies.** Nothing in this service talks to Samsung servers or uses Samsung accounts.

**What Watch Bridge does** (`services/webproxy/WebProxy.java`, tests `WebProxyTests`; the app's
policy `LocalNetworkGuard`): destinations are checked after DNS resolution and the checked
address is the one connected to; only public unicast addresses and ports 80 and 443; on top of
that, `LocalNetworkGuard` refuses the phone's own networks (on-link routes such as an IPv6 home
LAN) and the phone's own addresses. `TRACE` is refused. Limits: 32 connections, 15 s connect and
120 s idle timeouts, 2 MiB queued per connection (more closes it). Each connection logs its
method, host and port; paths, payloads and full URLs aren't logged. The feature has its own
switch in Settings. `LocalNetworkGuard` needs `ACCESS_NETWORK_STATE` to list the phone's
networks; until that permission was declared it refused every connection.

**On a real Galaxy Watch3** (FINDINGS §71), with the watch's Wi-Fi off the watch's apps go online
through the proxy: Samsung's push server (`gld.push.samsungosp.com:443`), the weather app
(`api.weather.com:443`), and voice input, which fetches Samsung's speech terms from
`tos.samsung-svoice.com` (ports 80 and 443) and sends speech to
`cs-us2-rel-http-n66.samsung-svoice.com:443`.

**Servers asked over HTTPS instead** (`WebProxy.HTTPS_ONLY`; 2026-12-22, watch and phone logs). The
microphone of the watch's keyboard first fetches Samsung's speech terms, with a plain
`GET http://tos.samsung-svoice.com/getTermsVersion?...`. That server now answers only with a 301 to
the same address over HTTPS. The watch's log shows the 470-byte answer arriving and the keyboard
closing the connection 4 ms later, without ever asking over HTTPS, so its privacy notice waited
forever (Watch3, watch Wi-Fi off). That the keyboard doesn't follow redirects is INFERRED. For the
hosts in that list, a plain request on port 80 now goes to port 443, with the server's certificate
checked, and the watch gets the answer as if it had asked there. To add one: check in the phone's log
(`WebProxy`) and with `curl -v` that the server only redirects, and in a watch log that the client
gives up; then add the host with who asks and the date.

**HERE maps no longer work** (2026-12-14, watch and phone logs). "Send location" in the watch's
Messages app opens the watch's map app (`com.samsung.mapcontrol`), whose Tizen maps plugin uses
HERE's old map service, after HERE's own consent screen (`org.tizen.heremaps-uc`). Through the
proxy:
- `reverse.geocoder.api.here.com:443` (the address of a position) no longer exists: the phone
  can't resolve the name, the proxy aborts the CONNECT, and the watch logs "Proxy CONNECT aborted",
  "Network unreachable" and "reverse-geocode failed". VERIFIED.
- `1.base.maps.api.here.com` to `4.base.maps.api.here.com:443` (map tiles) still resolve, and the
  proxy tunnels about a hundred connections in ten seconds, but the watch logs "Failed to get the
  tile a lot of times". That HERE refuses the watch's built-in app credentials is INFERRED: the
  proxy only sees the TLS tunnel.

Watch Bridge can't answer for HERE: the plugin talks TLS to HERE's names, and the proxy can't stand
in for them without a certificate the watch trusts. Samsung's phone app would fail the same way,
so location sharing from the watch is lost on any phone.

**The watch's trusted certificates are frozen** (2026-12-14, read from a Galaxy Watch3). The
watch's apps check TLS certificates themselves against `/etc/ssl/ca-bundle.pem`, a link to
`/opt/var/lib/ca-certificates/ca-bundle.pem` (owner root, group `security_fw`), which comes with
the firmware: on R850XXU1DWK2, Samsung's last Watch3 firmware, it is dated 2023-11-28 and holds
172 roots. By 2026-12-14, 32 had expired (among them AddTrust, Baltimore CyberTrust and DigiNotar)
and 31 more expire before 2030; newer roots such as GTS Root R1/R4, ISRG Root X2 and Microsoft's
2017 root are missing. ISRG Root X1 (to 2035), DigiCert Global Root G2, USERTrust RSA and Amazon
Root CA 1 (to 2038) are there. Only a firmware update changes the list, so a service that moves to
a root the watch lacks stops working over TLS from the watch. The proxy only tunnels TLS and can't
help, and neither Watch Bridge nor the debug shell can write the file. The watch's certificate
service (`cert-server`) can disable and add roots and then rebuilds the bundle, but a test client
run from the debug shell could not connect to it: only Samsung's platform-signed apps can, and new
watch apps can't be signed any more (INSTALL.md). VERIFIED on the watch, 2026-12-14.

Distrusted roots the watch still trusts (same bundle, 2026-12-14): 36 roots of CA operators that
browsers have distrusted, so the watch would still accept a certificate from them: DigiNotar
(compromised 2011), the Symantec roots (VeriSign, Thawte, GeoTrust; distrusted 2018), WoSign and
StartCom (2016-17), TrustCor (2022), Camerfirma (2021), PROCERT, e-Tugra and CNNIC. Three of the
VeriSign roots also have 1024-bit RSA keys. Watch Bridge can't block them: the proxy sees only
`CONNECT host:443` and the TLS tunnel, never the certificate, so it can't tell which CA signed a
connection; only blocking known hosts would be possible.

**The watch's proxy address and Wi-Fi** (Galaxy Watch3, firmware R850XXU1DWK2, 2026-12-14, with the
watch's Wi-Fi on and the phone connected; read from the watch's `/proc/net/route` and
`/proc/net/fib_trie`, VERIFIED):
- `web-proxyd` keeps its `dummy0` interface up while Wi-Fi is on. `192.168.153.100` is one of the
  watch's own local addresses, and the whole `192.168.153.0/24` range is routed to `dummy0`; Wi-Fi
  carries the default route. So traffic for the proxy address `192.168.153.100:8080` stays on the
  watch and can't leave over Wi-Fi, even if a device on the Wi-Fi network uses that address. A side
  effect: on a Wi-Fi network that itself uses `192.168.153.x`, the watch can't reach those hosts.
- `web-proxyd` listens on ports 8080 and 8081 on all addresses, and a TCP connection to both ports
  from another computer on the same Wi-Fi network was accepted (connect only; nothing was sent).
  INFERRED from that: a device on the same Wi-Fi network could send requests to the watch's proxy,
  which would relay them to the phone; Watch Bridge would refuse local-network destinations but
  can't tell these requests from the watch's own. This is the watch's design and can't be changed
  from the phone. It needs the watch's Wi-Fi on; turning the watch's Wi-Fi off on untrusted
  networks closes it, and the watch still gets internet through the phone.

## 7. UNKNOWNs

- Which exact channel the watch sends on. 501 is inferred from sapd, and the Samsung phone ignores the channel (`Prov:70`).
- Whether the watch ever splits a non-chunked request body across several M1s (which Samsung would drop, §3.2), or reuses a tid for keep-alive. Answered 2026-12-14, firmware R850XXU1DWK2, `web-proxyd` `http-server.c`, VERIFIED in the daemon's code and log strings: for a plain HTTP request it reads the client socket into a buffer, parses the request line and `Content-Length:`, and **waits for the whole body** ("wait for message body", then "complete hMessage sent" logging `t_len`/`hdr_len`/`c_len`/`body_len`) before sending header and body as one M1; a request with no body ("No message body is expected") is sent at once. So the watch does **not** split a known-length body. `CONNECT` and any request with `Transfer-Encoding: chunked` (three case spellings matched) ignore `Content-Length`: chunked bodies and tunnel data then stream as read. tids are slots 0..255 handed out round robin and freed on FIN.
- How the Tizen side reacts to type 3 (never sent by Samsung), to an HTTP error body before FIN, or to a FIN sent before the `200 Connection established`. (Partly answered 2026-12-14, firmware R850XXU1DWK2, `web-proxyd` `__w_proxy_util_process_apdu_data`, VERIFIED in the decompiled code: it accepts main 1 with sub 1 or 2 only; type 3 is logged "Invalid HTTP response" and closes the transaction; type 4 with first payload byte 1 is the FIN and closes it; type 2, and type 4 with any other byte, is passed to the client as data. Its own close is main 1, sub 1, type 4, payload `0x01`, matching Samsung's phone. The other two cases are still UNKNOWN.)
- ~~When the watch uses sub 2 (mobile data) and the special host `com.samsung.accessory.sawebproxy`.~~ Answered 2026-12-14 (§3.6, §3.7): sub 2 for clients of the watch's proxy port 8081 (none seen in practice); the special host is not in the Watch3's `web-proxyd`.
- Watch-side timeouts. Answered 2026-12-14, firmware R850XXU1DWK2, `web-proxyd`, VERIFIED in the daemon's code: there is **no per-transaction or idle timeout**. Client and remote sockets are event-driven (`g_io_add_watch`) and are torn down only on FIN, socket error or SAP link loss. The one `g_timeout_add_seconds` use is a connection-setup retry timer for `findPeerAgent` / `createServiceConnection` ("Try to findPeer again: count/timeout"), with the interval held in a global, not a fixed constant. Watch-side behavior when the SAP link drops mid-transaction is that all of its tids die (slots reset on disconnect).
- The semantics of the integers in `SAFrameworkServiceChannelDescription(…, 0, 0, 5, 0)` (`Def:24-25`).
- The maximum M1 size the watch sends. Answered 2026-12-14, firmware R850XXU1DWK2, `web-proxyd` `http-server.c`, VERIFIED in the daemon's code: the client socket is read in chunks of **32768 bytes** (`0x8000`), so tunnelled CONNECT data and chunked bodies go out in M1s of at most that size. A buffered plain-HTTP request (header plus known-length body, §3.2) is sent as one M1 and so can exceed 32768; it is still bounded by SAP's max allowed data size, which is not in this code. (The daemon's separate "Host for Local Test" direct-connect path uses a 65535-byte read buffer and is not used in proxy mode.)
