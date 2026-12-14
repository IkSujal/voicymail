Voicymail
=========

Live voicemail for rooted Android 17 devices running Vector (libxposed API 102). Voicymail uses Android's local voicemail service and Telecom hooks to handle unanswered calls on the phone. The live transcript screen lets you pick up in the stock dialer or end the call.

Build
-----

Use JDK 17, Android SDK platform 35 and build-tools 35.0.0. For a quick local check, run `./gradlew testDebugUnitTest compileDebugKotlin`. GitHub Actions uses Gradle 8.11.1 and runs the full build on pushes, pull requests and manual dispatches.

```sh
./gradlew testDebugUnitTest assembleDebug lintDebug
./scripts/verify_apk.py
./scripts/build_magisk_zip.sh
```

The workflow uploads both build outputs.

- `app/build/outputs/apk/debug/app-debug.apk`
- `build/livevoicemail-privapp-magisk.zip`

Setup
-----

1. Install the debug APK, enable Voicymail in Vector with `system` scope, and flash the module ZIP in APatch or Magisk. Reboot after installing or changing the hooks.
2. Open **System** to verify permissions, set the ring timeout and run **Run Audio Self-Test** while the phone is idle.
3. Select the language for new calls in **System** or **Inbox**. Hindi is the default. Hindi and Indian English use bundled Vosk models and keep speech recognition on the device.
4. In **Greeting**, choose a script preset or enter your own text. Studio Neural sends the script to Microsoft and Google Network uses Google speech services during rendering. Google Local uses installed voices. Pre-render and preview the greeting before taking calls. You can also record up to 30 seconds or import the first 42 seconds of an audio file. The 1–3 second beep defaults to 2 seconds. Calls play the saved greeting offline.
5. Optionally allow contacts in **Inbox** or **System** to show saved names above callers’ numbers.

On the tested Android 17 holi configuration, **Hinglish** is an optional online mode. It sends caller audio from `VOICE_DOWNLINK` to Google Speech with the Hindi locale. Offline Hindi runs alongside it and takes over if the service fails. Voicymail saves recordings and transcripts locally.

Audio verification
------------------

The manual self-test opens and releases the downlink recorder, briefly requests call redirection, and plays 250 ms of silence through the same 16 kHz stereo track used for greetings. It makes no call. On holi, the track copies Android's call-redirection attributes and uses voice communication so audio policy selects `incall_music_uplink`. A telephony device ID alone cannot distinguish this output from `voice_tx`.

Match the reported session ID in `adb shell dumpsys media.audio_flinger` with the corresponding output in `adb shell dumpsys media.audio_policy`. Check for increasing writes on `AUDIO_OUTPUT_FLAG_INCALL_MUSIC`. Handles can change after reboot. A live test call is still needed to confirm that the caller hears the greeting and beep, and that picking up restores two-way audio and the dialer.
