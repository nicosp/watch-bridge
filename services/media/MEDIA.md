> **SUPERSEDED (2026-11-22):** everything below was guessed and is wrong. Real specs: ../filetransfer/SAFT-WIRE.md,
> ../gallery/GALLERY.md, ../voicememo/VOICEMEMO.md, ../musictransfer/MUSIC-TRANSFER.md. Code: filetransfer/Saft.java.

# Media transfer — music / gallery / voice (medium tier)

All three send a file to the watch the same way: a {"msgId":...} control message
(host-manager envelope) carrying metadata, then a SAFT file transfer. One helper
(MediaTransfer.java) covers all three, configured per provider.

| Provider | channel | control msgIds (examples, VERIFIED names) | metadata fields |
|---|---|---|---|
| samusictransfer | 1001 | music_auto_transfer_*, key_send_item_info, key_playlist_ids, manual_image_transfer | title, uri, _id, data, _data |
| sagallery | 4444 | sending_images_list, sendinglist, max_image_limit | filename, _data, count, list |
| savoicerecorder | 2738 | voicerecorder_transfer_now, transfer_filepath, transfer_filesize | memo, _id, _data, notification_file_path |

## Send flow (MediaTransfer.buildSend)
1. control: {"msgId": <provider msgId>, ...metadata}      (HmJsonCodec)
2. SAFT SETUP_REQ (id, FileName, FileSize, dest)          (SaftCodec)
3. SAFT data chunks [0x01]+bytes, sized to transport       (SaftCodec)
4. SAFT COMPLETE_REQ                                        (SaftCodec)
reassemble() rebuilds the file from the chunk frames.

## Status
Flow + framing verified & unit-tested (MediaTests, 11 tests). TODO(capture): the
exact metadata field set each provider expects, and whether music-transfer syncs
whole playlists (its *_playlists_* msgIds suggest batch transfers). (Answered by the specs above, 2026-12-14:
music auto-sync sends whole playlists in `start-rsp`, MUSIC-TRANSFER.md A.3.3; this file stays superseded.) The underlying
SAFT engine and control envelope are done.
