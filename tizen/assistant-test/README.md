# Assistant test: the phone's voice assistant through the watch

Test for one question: can the watch start the phone's default voice assistant over Bluetooth
hands-free, so that you speak into the watch and hear the answer from it?

The idea: a hands-free device can send `AT+BVRA=1` ("start voice recognition") to the phone,
and Android then starts the default assistant. That alone opened the assistant on the phone's
microphone (below), so Watch Bridge now opens the call-audio link (SCO) to the watch itself
before opening the assistant. Watch Bridge still handles no audio: Android routes it.

What the Watch3 firmware shows (R850XXU1DWK2, read 2026-12-16):

- The watch's Bixby never sends its voice to the phone. It talks to Samsung's servers itself;
  the phone's Bixby service only carries settings and account data. Redirecting Bixby is not
  possible.
- The hands-free agent (`/usr/bin/bluetooth-hf-agent`, D-Bus name `org.bluez.hf_agent`, object
  `/org/bluez/handsfree_agent`, interface `org.tizen.HfApp`) can send `AT+BVRA`:
  - `VoiceRecognition(int status)` sends `AT+BVRA=<status>`, but its D-Bus policy requires the
    `bluetooth.admin` privilege.
  - `SendAtCmd(string atcmd)` sends any AT command (up to 118 characters, `\r` added) while the
    hands-free link is up, and the policy checks no privilege for it.
- Nothing on the watch calls either one for this; only a Bluetooth unit test does.

Both need the hands-free link: **Bluetooth call audio must be on** for the watch in the phone's
Bluetooth settings.

## What was tried (2026-12-16, Galaxy Watch3, Android phone)

`AT+BVRA=1` sent from the debug shell (below) reached the phone, and the phone's assistant
opened and answered "what time is it". But it listened on the **phone's** microphone: the phone
answered the watch `ERROR` (then `+CME ERROR: 0`), and no call-audio link was opened. Android
opens the assistant when a headset asks and then waits for the assistant to take the Bluetooth
link; this assistant didn't.

Watch Bridge can't start voice recognition towards the watch either: the Watch3 doesn't list it
among its hands-free features (`AT+BRSF=695`, bit 3 not set), so Android refuses with "voice
recognition not supported on the device" (0.0.27). So Watch Bridge opens the call audio itself (`app/.../AssistantBridge.java`, Developer options > "Voice assistant through the watch (test)"):
it puts the phone's audio in communication mode, as a VoIP call does, and makes the watch's
Bluetooth call audio the communication device, which opens the link; then it opens the
assistant, and undoes both after 30 seconds. The watch asks for it with a vendor AT command, which Android hands to apps:
`AT+XEVENT=WATCHBRIDGE,ASSIST` (and `,STOP`).

Two more obstacles, found with 0.0.28: the watch closes call audio a non-Samsung phone opens for a
call the watch didn't dial or answer, unless the phone answered Samsung's `AT+BSSF=8` at connect;
and Google's app takes `VOICE_COMMAND` only from the system. 0.0.29 sends the `+BSSF` answer
before each start and opens the assistant with `ACTION_ASSIST` (FINDINGS.md §77).

From 0.0.32 the watch app sends the `XEVENT` and then `AT+BVRA=1`. The voice request makes Android
open the listening assistant and make the watch its active call-audio device, which apps can't do;
Watch Bridge, waiting for that, then opens the call audio, and Android moves the assistant's
microphone input to the watch. (The other way round, as in 0.0.31, the `XEVENT` waits about 5 s for
Android's answer to the voice request, and the assistant listens on the phone meanwhile.) To try it
from the debug shell, send the two in that order:

    sdb shell 'dbus-send --system --print-reply --dest=org.bluez.hf_agent /org/bluez/handsfree_agent org.tizen.HfApp.SendAtCmd string:"AT+XEVENT=WATCHBRIDGE,ASSIST"'
    sdb shell 'dbus-send --system --print-reply --dest=org.bluez.hf_agent /org/bluez/handsfree_agent org.tizen.HfApp.SendAtCmd string:"AT+BVRA=1"'

The app starts the assistant each time it is launched, not only from its button. Set it as the
watch's double press of the Home key (in the watch's settings, under Advanced)
and a double press starts the phone's assistant through the watch.

The Bixby key can't do this. When Bixby starts, the watch asks the phone for Samsung's Bixby service
(`/system/BixbyVoiceSAPService2` in a capability query), so Watch Bridge sees it, but only the
watch's own `AT+BVRA=1` makes Android open the listening assistant and make the watch its active
call-audio device; the phone can't make the watch send it, and Bixby's screen takes the microphone.

## Test 1: from the phone, then from the debug shell

1. In Watch Bridge: Developer options > Voice assistant through the watch (test) > **Start
   now**. Does the assistant listen through the watch and answer on it?
2. Turn on **Let the watch start it** there, then from the watch's debug shell:

   On the watch: Settings > About watch > Software > tap the software version 5 times, then
   Developer options > Debugging and Wi-Fi debugging. On the PC: `sdb connect <watch IP>:26101`
   (accept on the watch), then:

   ```
   sdb shell 'dbus-send --system --print-reply --dest=org.bluez.hf_agent /org/bluez/handsfree_agent org.tizen.HfApp.SendAtCmd string:"AT+XEVENT=WATCHBRIDGE,ASSIST"'
   ```

What to note:

- The watch's log shows the phone's answer: `sdb shell 'cat /dev/log_system'` and look for
  `bluetooth-hf-agent` lines (`OK`, `ERROR`). Watch Bridge's log (Export diagnostics) has the
  `Assistant` lines: whether the command arrived, the call audio coming up, the watch as
  communication device, the assistant opening.
- Whether the assistant listens on the watch, and whether its answer is heard on the watch.

## Test 2: a watch app

`main.c` and `tizen-manifest.xml` are a minimal native app (Wearable 5.5): one button sends
`AT+XEVENT=WATCHBRIDGE,ASSIST` through `SendAtCmd`, a second `AT+XEVENT=WATCHBRIDGE,STOP`, and a
label shows the D-Bus result. "Let the watch start it" must be on in Watch Bridge.
It asks for no privilege, because the policy checks none for `SendAtCmd`.

Building and signing it needs Tizen Studio and a Samsung developer certificate tied to your
watch:

1. Install Tizen Studio (with the CLI), and in its Package Manager the Wearable 5.5 native SDK
   and, under Extension SDK, "Samsung Certificate Extension".
2. Certificate Manager > new profile > **Samsung** certificate, device type **Mobile/Wearable**.
   Sign in with a Samsung account (on the PC; the watch needs none). For the distributor
   certificate, with the watch connected over sdb, it reads the watch's DUID and puts it in the
   certificate; only that watch will accept apps signed with it.
3. Create a project: `tizen create native-project -p wearable-5.5 -t basic-ui -n assistanttest`,
   then replace its `src/main.c` and `tizen-manifest.xml` with the ones here (the project's own
   header in `inc/` can be deleted; `main.c` needs none).
4. Add GIO to the build: in the project's `project_def.prop`, set
   `USER_LIBS = gio-2.0 gobject-2.0 glib-2.0` (they are on the watch; if the build cannot find
   the headers, add `USER_INC_DIRS` for `glib-2.0/gio` in the rootstrap).
5. Build, package and install:

   ```
   tizen build-native -a arm -c gcc -C Debug -- assistanttest
   tizen package -t tpk -s <certificate profile> -- assistanttest/Debug
   sdb install assistanttest/Debug/*.tpk
   ```

6. Open "Assistant test" on the watch and tap **Start assistant**.

The debug shell could call the agent on the Watch3 (its user is `owner`, label `User::Shell`),
so the app, which reaches it the same way, is expected to work too.

If the app's call is refused where the shell's worked, the label shows the error.

Results go in FINDINGS.md with the phone model, Android version and assistant used.
