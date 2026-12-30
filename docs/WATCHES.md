# Supported watches


Watch Bridge's protocols were worked out from the Galaxy Watch3 plugin (no Samsung
code is in Watch Bridge). Samsung's plugins for the other Tizen watches were
compared with it (`FINDINGS.md` §63–§64):

- **Every Tizen watch uses the same transport.** All five plugins embed the
  byte-identical Samsung Accessory Service, so the Bluetooth protocol, the WSM
  authentication and the audited WSM library are the same for all of them.
- **The watch services Watch Bridge implements are the same too.** The newer
  plugins declare exactly the services and channels the Watch3 plugin declares,
  and every message Watch Bridge sends exists in them.

| Watch | Models | Year | Samsung plugin | Expected support | Confirmed on a real watch |
|---|---|---|---|---|---|
| Galaxy Watch3 | SM-R840, SM-R850; LTE SM-R845, SM-R855 | 2020 | Galaxy Watch3 Plugin (`gearnplugin`) | Reference model | SM-R850, firmware R850XXU1DWK2, December 2026 ([FEATURES.md](FEATURES.md)). SM-R840, firmware R840XXU1DWK2: a user reported the camera remote working, shutter and live preview, with Watch Bridge 0.1.6 and a Motorola phone without Google services, December 2026 ([#27](https://github.com/nicosp/watch-bridge/issues/27)) |
| Galaxy Watch Active2 | SM-R820, SM-R830; LTE SM-R825, SM-R835 | 2019 | Watch Active2 Plugin (`gearrplugin`) | Same as Watch3: same code, different package name | Not yet |
| Galaxy Watch Active | SM-R500 | 2019 | Watch Active Plugin (`gearpplugin`) | Same services and messages | Not yet |
| Galaxy Watch | SM-R800, SM-R810; LTE SM-R805, SM-R815 | 2018 | Galaxy Watch Plugin (`geargplugin`) | Same services and messages | Reported working by a user: SM-R805F, firmware R805FXXU1HVG1, Watch Bridge 0.0.10, December 2026 ([#1](https://github.com/nicosp/watch-bridge/issues/1); features not listed one by one) |
| Gear Sport | SM-R600 | 2017 | Gear S Plugin (`gearoplugin`) | Very likely: lacks only Bixby and stickers, which Watch Bridge doesn't implement; older watch firmware is untested | Not yet |
| Gear S3 frontier, classic | SM-R760, SM-R770; LTE SM-R765, SM-R775 | 2016 | Gear S Plugin (`gearoplugin`) | Very likely: its last firmware speaks SAP 4.1 (no Samsung library needed) and has the Watch3's services and host-manager messages (FINDINGS §65) | Not yet |
| Gear S2, S2 classic | SM-R720, SM-R732; 3G SM-R730, SM-R735 | 2015 | Gear S Plugin (`gearoplugin`) | As Gear Sport, but its 2015 firmware speaks SAP 3.2: Samsung's library needed there (later firmware unknown) | Not yet |

Letters after the model number (SM-R850**F**, SM-R765**V**) mark the region or carrier and
don't change support. Not covered: the Gear S (SM-R750, 2014; an older generation, doable if
someone with one can test, FINDINGS §65), Gear Fit2 and Fit2 Pro
(SM-R360, SM-R365), and the Galaxy Watch4 (SM-R860 to SM-R890) and later, which run Wear OS.

Whether a watch also needs Samsung's library depends on its firmware's SAP
version, not its model: see the table of firmwares read so far, by Tizen
version, in [GET-SAMSUNG-LIBRARY.md](GET-SAMSUNG-LIBRARY.md#which-watches-need-it).

Most features have been tried on one Galaxy Watch3 only (SM-R850, FINDINGS.md §71). For the
other models, support is expected from the code, apart from the users' reports in the table. **Have one of the others?** Even "it
connected" or "it didn't" helps: open a
[watch report](../../../issues/new?template=watch-report.yml), and the last column is
filled in from those reports (model number, firmware, date). LTE-only features (call
forwarding, eSIM) are not implemented for any model. Wear OS watches (Galaxy
Watch4 and later) use a different system and are not supported.
