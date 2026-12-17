> **SUPERSEDED (2026-11-22):** new notifications are binary TLV v2, not JSON. The real wire format,
> from Samsung's code, is in NOTIFICATION-WIRE.md. Sections below about JSON bodies are wrong.

# Notification service (sanotificationservice) — protocol spec

Reverse-engineered from the Watch3 plugin
`com.samsung.accessory.goproviders.sanotificationservice`. This is the message
format that rides on **one SAP service channel** — it sits above the transport
(../../sap) and the crypto (../../wsm-test). Forwarding phone notifications to the
watch is the single highest-value feature, so it's spec'd first.

## Where it sits

```
phone notification (Android NotificationListenerService)
  -> NotificationCodec: build wire bytes            <- this spec
  -> SAP send on channel 104, plain (Samsung uses send, not secureSend) <- transport (sap/)
  -> RFCOMM -> watch
```

## Wire framing (VERIFIED from PacketParser)

Every notification-service packet starts with ONE header byte:
```
byte 0:  [ protocolVersion : high nibble ][ messageType : low nibble ]
         version = (b0 >>> 4) & 0x0F
         type    = b0 & 0x0F
```
Then the body, whose encoding depends on `version`:

| version | name | body |
|---|---|---|
| 2 | `_PROTOCOL` | legacy binary attribute TLV (ANCS-like) |
| 3 | `ADDITIONAL_PROTOCOL` | binary attribute TLV |
| 4 | `JSON_PROTOCOL` | UTF-8 JSON string (rest of packet) |
| 15 | `INIT_PROTOCOL` | init/header handshake packet |

The JSON path (version 4) is the clean one and what to target first.

## Message types (VERIFIED from Constants)

Low nibble `type` — the notification action:
| code | meaning |
|---|---|
| 0 | NEW_WITH_POPUP (new notification, wake/popup) |
| 1 | REMOVED (dismissed on phone) |
| 2 | READ |
| 3 | ADDITIONAL_INFO |
| 4 | SHOW_ON_DEVICE |
| 5 | NEW_NO_POPUP (new, silent) |
| 6 | APP_DATA_INFO |
| 7 | LAUNCH_APP_BY_APP_ID |
| 8 | READ_ALL |
| 9 | CLEAR_ALL |
| 10 | ACTION_REQUEST (watch invoked an action) |

Read states (in payload): INIT(0), READ(1), SENT(2), SENT_WITH_POPUP(3).

## JSON body (PARTIAL — fields confirmed present; full schema is TODO(capture))

Confirmed JSON keys seen in WearableJsonBuilder / handlers:
`title`, `user_display_name`, `user`, `conversation_title`, `messages`,
`action_id`, `hint_hide_icon`, `key`, `value`, `reason`, `power`, `keyguard`.

A NEW notification JSON is (best reconstruction — exact key names/nesting for
some fields need a capture to confirm):
```json
{
  "title": "<sender / app title>",
  "messages": [ { "user_display_name": "...", "value": "<text>" } ],
  "hint_hide_icon": false
}
```

## Incoming control messages (watch -> phone), msgId-based JSON

Handled by PacketParser.treatJSONPacket via JSONUtil.HMMessage msgIds, e.g.:
`MGR_NOTIFICATION_GEAR_APP_BLOCK_REQ` / `_RES`,
`MGR_NOTIFICATION_GEAR_APP_UNBLOCK_REQ` / `_RES`.
Watch-originated actions arrive as type=ACTION_REQUEST(10) with an `action_id`.

## TODO(capture) — needs one real watch session (bridge.log)

(Status 2026-12-14: all four are closed. 1 from the plugin's declarations (channel 104);
2 and 3 superseded by the TLV v2 format in NOTIFICATION-WIRE.md, which the real Watch3 shows
(FINDINGS §71); 4 is the INIT in NOTIFICATION-WIRE.md §6, which the real watch sends and
Watch Bridge parses, including its clear lists (FINDINGS §71).)

1. The SAP **service-connection profile id / channel** for this service (how the
   notification channel is opened) — not in the Java; read it from capability
   discovery in a capture.
2. The exact JSON schema of a NEW notification (key names, nesting, icon/bitmap
   encoding, timestamp, app id, seq number).
3. The legacy binary attribute TLV layout (version 2/3) — the parser
   `generalParsingHeader()` has 604 instructions jadx did not decompile; only
   needed if the Watch3 negotiates version 2/3 instead of 4.
4. The INIT(15) handshake packet contents (sent once at channel open).

## Status

Implemented to Samsung's real wire format (NOTIFICATION-WIRE.md): `NotificationCodec.java`
builds binary TLV v2 packets (JSON only for v4 control messages), `NotificationForwarder`
sends them on channel 104, tested by `NotiCodecTests` and the simulated watch. Of the
TODO(capture) list above, item 1 is resolved (channel 104, from the plugin's declarations) and
items 2–3 are superseded by the TLV format. The real Watch3 shows the notifications correctly
(FINDINGS §71).
