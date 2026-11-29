# Jarvis

Jarvis is an Android TV assistant with a dark chat interface, Wi-Fi wake, playback controls, app launches and hands-free voice commands. It uses Kotlin and Jetpack Compose. TV commands, speech recognition, and optional language interpretation run locally.

[Download Jarvis 1.2](https://github.com/sam02324/HOME-REM/releases/download/v1.2.0/jarvis.apk). The APK supports Android 6 or newer on ARM phones. Install it over the previously signed `jarvis.apk` to keep your addresses, pairing and any installed model. Android may require uninstalling an older APK that used a different signing key.

## Set up a TV

1. Connect the phone and TV to the same home Wi-Fi. Open **Jarvis → Settings** and enter the TV’s local IP and **Wi-Fi MAC** address. On the Vu, check **Network & Internet** or **About → Status**. Save the settings.
2. Type **Wake TV** to send a wake signal. For claps, enable **Wake on double clap**, save, and tap **Listen**. Two claps only wake the TV. Leave that switch off to watch the detection counter in Settings without sending a wake request. Adjust **Clap sensitivity** if the counter rises during ordinary room noise.
3. With the picture on, open **Settings → Pair TV** and enter the six characters shown on the TV. Try **Open Netflix**, **Pause the TV**, or **Turn off the TV**. The remote protocol can report whether a command was sent. Look at the screen to verify what the TV did.
4. To use voice, enable **Offline voice commands**, save, and tap **Listen**. Wait for **Offline voice ready**, then say **“Jarvis, open Netflix”**, **“Jarvis, pause the TV”** or **“Jarvis, turn off the TV.”** Use **Pause** in the app or its notification to stop listening. After restarting the phone, open Jarvis and start listening again.

Type **Check connection** to test reachability. A responding port cannot confirm that the picture is on. After a Wi-Fi interruption, the next command opens a fresh connection. If the router assigns a different TV IP, update it in Settings. Network checks and commands use the home Wi-Fi and do not require internet access.

## Control playback and launch apps

| Task | Type in Jarvis or say after “Jarvis” |
| --- | --- |
| Pause or resume | **Pause the TV**, **Resume playback** |
| Adjust sound | **Volume up**, **Volume down**, **Toggle mute** |
| Navigate | **Go home**, **Go back**, **Move left/right/up/down**, **Press select** |
| Open an app | **Open Netflix**, **Open YouTube**, **Open Prime Video** |

When the paired TV is asleep or unreachable on the same Wi-Fi, an app-launch request attempts Wi-Fi wake and waits for the remote service before sending the app link. The TV must support wake and app-link launch, and the selected app must be installed. Playback keys depend on the active TV app. Jarvis sends commands locally. Streaming apps still use their own internet connection and accounts.

## Use natural-language TV requests

In **Settings → Offline AI**, check the phone’s compatibility and choose **Download model**. Jarvis uses [Qwen2.5 0.5B Q4_K_M](https://huggingface.co/Qwen/Qwen2.5-0.5B-Instruct-GGUF/blob/main/qwen2.5-0.5b-instruct-q4_k_m.gguf) with [llama.cpp](https://github.com/ggml-org/llama.cpp). The 491 MB model download is separate from the APK. Keep at least 550 MB free for installation. You can also import the linked model file.

Try “Hold the movie here” or “Let’s watch something on Netflix.” Jarvis interprets these requests locally and asks before executing an inferred command. **Is it working?** gives setup instructions or runs a live connection check. Exact typed commands, voice commands and claps work without the model.

Inference needs a 64-bit Android installation and enough available memory. On an older phone, use short requests, or pause the microphone listener while Jarvis interprets a request. Chat history is stored on the phone and can be cleared in Settings. Voice uses the bundled [Vosk model](https://alphacephei.com/vosk/android).

## Compatibility confirmed during development

- The OPPO A57 runs Android 6.0.1. The first screen-off double-clap test passed on that phone. Compatibility and speed of the optional native model depend on the phone’s installed Android ABI and available memory.
- The Vu identifies itself as **HiSmartTV A4** and runs Android TV 9. Its remote and pairing ports were reachable, and the Google TV remote worked after power cycling without asking for a new code.
- With **Wake on Wireless Network** enabled, a direct wake packet restored the picture after short standby and again after about 10 minutes. A wake packet failed after the TV lost wall power and stayed off when power returned. Starting it with the physical remote restored Wi-Fi. Selecting **Power On Mode → On** made the TV start and rejoin Wi-Fi after wall power returned in a separate test. That setting can turn the picture on even if nobody is watching.
- The revised clap detector rejects more incidental sounds by checking the shape, duration, spectrum, and timing of each impact. Closely similar sounds, including claps in a TV show, can still trigger it. Use the counter with clap wake disabled to tune it for the room.

## Build from source

Use Java 17, Android SDK 36, NDK r26d, CMake, Ninja, and Python 3.12 or newer. Build the ARM64 model engine with `python tools/build_local_model.py --ndk <ndk-directory>`, then run `./gradlew :app:assembleRelease :app:lintRelease :app:testDebugUnitTest`. The APK packages the offline voice model and the native language engine. Download the Qwen weights separately. The release workflow signs the APK with the same Jarvis key used by prior signed APKs.

For an x86-64 emulator, add `--abi x86_64` when building the engine and pass `-PjarvisEmulator` to `:app:assembleDebug`.
