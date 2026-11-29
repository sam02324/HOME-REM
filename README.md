# Jarvis

Jarvis will let an Android phone control and troubleshoot a compatible smart TV over the local network. Clap twice to wake the TV, or use chat and optional hands-free voice commands to turn it on or off. The planned app uses Kotlin, Jetpack Compose, and `AudioRecord`. Audio stays on the phone and is processed in memory. The project requires no additional hardware, subscriptions, or paid APIs.

The [GitHub preview APK](https://github.com/sam02324/HOME-REM/releases/download/v0.3.0-compat/jarvis.apk) runs on Android 6 or newer. Install it over the signed `jarvis.apk` from v0.2 to keep TV setup. Keep the phone on the TV's Wi-Fi. Listening sessions in this preview stop after one hour.

1. In **TV setup**, save the TV's local IP address and Wi-Fi MAC address. Type **Wake TV** to test the network wake signal. Enable **Wake on double clap** and tap **Start listening** to use claps with the phone locked.
2. With the TV showing a picture, tap **Pair TV** and enter the six characters displayed on the TV. Type **Turn off the TV** to test the standby command. This sends an explicit sleep key over the local TV connection.
3. In **TV setup**, enable **Offline voice commands** and start or restart listening. Wait for the voice status to say it is listening. Say **“Jarvis, turn off the TV”** or **“Jarvis, turn on the TV.”** Recognition uses a bundled Vosk model and requires no additional app or internet connection. [Vosk Android](https://alphacephei.com/vosk/android)

Type **Check TV** to check the saved address. Continue to use Google TV as the manual remote. The pairing and real TV response from the OPPO still need verification on the Vu.

The clap detector checks for two brief, similar, sharp sounds that rise clearly above the room noise and fade within a few tens of milliseconds. To tune it without waking the TV, switch off **Wake on double clap**, start listening, and watch the counter while the TV plays. Then try intentional double claps and adjust **Clap sensitivity** as needed. A clap played through the TV can still resemble a real clap at the phone microphone.

## Phase 1 · Check the Vu TV and OPPO

The Vu reports **HiSmartTV A4** and **Android TV 9**, with an October 2020 software build. Google lists `HiSmartTV A4` under Vu Televisions. The retail model number on the rear label can help identify model-specific standby settings. [Google Play supported devices](https://storage.googleapis.com/play_public/supported_devices.html)

The OPPO A57 runs **Android 6.0.1 (API 23)** and **ColorOS 3.0**. Keep `minSdk` at 23 and verify that Compose and its dependencies support that level. Some newer AndroidX versions require API 24. The **screen-off double-clap test passed** on the OPPO A57 with preview `v0.1.1-compat`. The counter increased while the phone was locked. [Android version table](https://developer.android.com/guide/topics/manifest/uses-sdk-element) · [AndroidX release notes](https://developer.android.com/jetpack/androidx/versions/all-channel)

A local check detected Android TV Remote v2 on the TV and reached both TCP ports, `6466` for remote control and `6467` for pairing. The Google TV remote works on the OPPO. Power-off, standby wake, and recovery after a power cut still need a live test. [Android TV Remote v2 implementation](https://github.com/tronikos/androidtvremote2/blob/main/src/androidtvremote2/androidtv_remote.py)

In the first wake attempt, several presses in the Google TV app changed the TV's standby light without bringing back the picture. The TV's Remote v2 service was absent from local discovery at that point. After the physical remote started the TV, local discovery and connections to both ports worked again. Repeat from a known state with one brief Power press to enter standby, then one press to wake. The first attempt does not establish which power mode the TV entered.

**Direct Wi-Fi wake passed twice.** The Vu's **Wake on Wireless Network** setting was enabled and Ethernet was disconnected. In the short standby test, a wake packet restored the picture and the remote port responded both before and after the packet. In a second test after about 10 minutes in standby, the port was unreachable before the wake packet, answered on the first check afterward, and the picture came back. Port reachability alone can't tell Jarvis whether the screen is on. Standby beyond 10 minutes remains unverified.

**Wi-Fi wake failed after a TV-only power cut.** With wall power restored and the router still running, the screen stayed black. The same wake signal used for both successful standby tests did not bring back the picture or the TV's remote service. After the physical remote turned the TV back on, it rejoined Wi-Fi at its previous address and both remote ports responded again. Google TV retained its pairing and worked without a new code.

The Vu shows **On**, **Standby**, and **Remember** under its power settings. With **On** selected, the TV started by itself after wall power was restored and rejoined the home Wi-Fi. Both remote ports responded afterward. **On** can turn the picture on after an outage even if nobody is watching. **Remember** is intended to resume the prior power state, but has not been tested on this Vu.

1. **Test the phone remote while the TV is on.** Connect both devices to the same home Wi-Fi. If the free **Google TV** app on the OPPO offers **TVs nearby** or **Remote**, select the Vu and enter the code displayed on it. Confirm that a navigation button works. If the OPPO can't install the app or the remote option is missing, use a compatible phone you already have or a paired Remote v2 client on the Windows PC for the TV test. The OPPO can still be the phone that runs Jarvis. [Google TV pairing instructions](https://support.google.com/googletv/answer/11136134)
2. **Test power during normal standby.** With the TV plugged in, use the phone remote to turn it off. Try to wake it from the phone after **1 minute**. Repeat from a fresh standby cycle after **15–30 minutes** so the first wake attempt doesn't affect the second. For the longer test, close and reopen the remote after the wait to check whether it can reconnect. Keep mobile data and Bluetooth off after pairing if the remote still works in that configuration. Record whether the TV wakes and whether the phone remote reconnects. If wake fails, look under **Network & Internet** or **Power & Energy** for settings such as **Network standby**, **Quick start**, or **Wake on Wi-Fi**. Record the exact names and retest if one is available.
3. **Test a Wi-Fi interruption.** While the TV is on, turn the phone's Wi-Fi off for 30 seconds, then reconnect it to the same network. Check that the phone remote controls the TV again without a fresh pairing code. This isolates a temporary phone disconnect from a loss of TV power.
4. **Test power restoration.** When convenient and while the TV is idle, put it in standby. Switch off its power at the wall for 30 seconds, then restore it. Keep the router on for this first test. Wait up to 3 minutes and record what the TV does on its own. Try the phone remote before touching the physical remote. If it fails, turn the TV on with the physical remote and check whether Wi-Fi and the saved phone pairing return. If practical, repeat with both the TV and router losing power and wait until the router has finished restarting. Record each result separately.

Use this template to report results in the project chat. Pairing codes, serial numbers, and network credentials can stay on the devices.

```text
Vu model / TV OS / firmware:
OPPO model / Android / ColorOS:
Google TV remote app available / paired / navigation works:
Phone remote turns TV off:
Wake after 1 minute / 15–30 minutes:
Network standby or power recovery setting, if present:
Phone Wi-Fi reconnects without re-pairing:
After TV-only power cut, TV starts or stays in standby:
Phone remote works after power returns without physical remote:
If manual power-on was needed, Wi-Fi and pairing return:
After TV + router power cut, TV and phone remote behavior:
```

If a Windows PC is already on the same Wi-Fi, an optional check for an Android TV Remote v2 endpoint is `Test-NetConnection -ComputerName <TV-IP> -Port 6466 -InformationLevel Quiet`. Replace `<TV-IP>` with the TV's current address before running it. Try it while the TV is on and again during each standby test. A successful TCP connection only confirms that the port responds. Verify power with the paired remote. A failed check can also mean the address changed or the network isolates devices. [Android TV Remote v2 implementation](https://github.com/tronikos/androidtvremote2/blob/main/src/androidtvremote2/androidtv_remote.py)

## What the tests decide

| Observed behavior | Next step |
| --- | --- |
| Phone remote turns the TV off and wakes it after extended standby | Confirm both directions with a paired local Android TV Remote v2 client. Test without internet access when practical before making an offline claim. |
| TV switches off but loses network access in standby | Check the exact model and firmware for documented Wake-on-Wi-Fi or network standby. Verify any supported wake method on the existing connection. Wired Wake-on-LAN support alone doesn't establish Wi-Fi wake support. |
| The TV works in standby but requires the physical remote after a power cut | Support normal standby. Restore the app connection once the TV reappears. A TV that starts with both its network and wake receiver disabled cannot be switched on over Wi-Fi in that state. |
| The phone app pairs but wake is inconsistent | Repeat the test for longer standby, and compare the TV's network and power settings before selecting a control method. |
| The TV uses a different OS or pairing never works | Use the model number to look for a documented local control method before choosing a protocol. |

## Jarvis chat interface

Use an original dark theme with a simple conversation layout. Keep the text box and send button visible, with optional voice input and a quick action for connection status. Put pairing, clap sensitivity, and hands-free voice controls in settings. Keep recent messages on the phone and let the user clear them.

Start with typed requests such as “Turn on the TV”, “Turn it off”, “Is the TV connected?”, and “Why won't it wake?”. Handle these requests locally. Base troubleshooting replies on what the app can observe, such as Wi-Fi availability, whether the paired TV responds, and whether its current power state is known. For example, if the TV is unreachable, say the app can't confirm its power state. Show the result of each clap or voice command in the same conversation.

## Direct TV control from Jarvis

Use the Google TV app as the manual remote for power, navigation, and volume. Jarvis handles clap and voice automation and offers TV commands and troubleshooting in chat.

Jarvis will send the same wake packet that worked from the PC, using the OPPO's home Wi-Fi connection. “Jarvis, turn on the TV” and the typed equivalent will request wake directly. A double clap can use the same wake action. To turn the TV off, Jarvis will use its own locally paired Android TV Remote v2 connection. [Android Wi-Fi socket API](https://developer.android.com/reference/android/net/Network) · [Android TV Remote v2 implementation](https://github.com/tronikos/androidtvremote2/blob/main/src/androidtvremote2/remote.py)

Double claps request wake only. They never send a standby command or a power toggle, including while the TV is already on. Turning it off requires an explicit voice command or a deliberate chat action. If Jarvis can only confirm it sent the wake request, show that result. TCP reachability alone can't confirm that the picture is on. Repeat the wake test after extended standby and power restoration to determine what the TV can recover from.

## Development after the compatibility check

1. Verify wake and standby commands over the supported local connection before wiring up automation. Track unknown or unreachable TV state and avoid replaying a power toggle after reconnecting.
2. Build a clap detector with adjustable sensitivity, an adaptive noise floor, and a narrow double-clap timing window. First verify detections without sending commands. Test single claps, intentional pairs, speech, music, and TV audio at the usual listening volume.
3. Keep the microphone foreground service that passed the locked-phone test in the preview. Repeat that check after integrating TV control. On recent Android versions, the user starts the listener from the open app. A phone reboot can require opening the app and starting it again. TV and router reconnects are separate from phone reboot behavior. [Android microphone foreground services](https://developer.android.com/develop/background-work/services/fgs/service-types#microphone)
4. Connect verified clap events to the wake action. Verify that clapping can wake the TV from standby and leaves the picture on while someone is watching. Test Wi-Fi loss, address changes, standby, and router recovery. Give the user a clear status when the TV is unreachable.
5. Verify the optional offline voice commands on the OPPO A57. The Vosk recognizer matches a short list of phrases from the same microphone stream as the clap detector. Test screen-off recognition, TV audio, and battery use. Launching Netflix on the Vu would also require a paired Android TV Remote v2 app-launch command and a test on the actual TV. [Android TV Remote v2 demo](https://github.com/tronikos/androidtvremote2/blob/main/src/demo.py)
6. Build the Compose chat screen and connect typed TV commands and troubleshooting to the same local TV controller used by the clap and voice features. Verify that replies reflect what the app can confirm and that the text box stays visible while typing on the OPPO A57.
7. Build the installable APK through GitHub Actions once the Android project is ready. Verify that the APK installs on the OPPO A57.
