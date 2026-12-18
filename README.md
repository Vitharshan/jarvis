# Jarvis: personal voice assistant for Android and Galaxy Watch

Built for a Samsung Galaxy M31 and Galaxy Watch 7.

- **"Hey Jarvis"**: always listening in the background. The wake word runs offline on the phone and needs no key.
- **Brain**: Google Gemini (one free key) or, optionally, Anthropic Claude
- **Voice**: Gemini's natural voice, falling back to the phone's British voice
- **Does things**: reminders, alarms, timers, weather, calls, WhatsApp/SMS drafts, opening apps, flashlight, YouTube, navigation, calendar, and long-term memory
- **Speaks up on its own**: rain alerts ("Rain is likely to start in about an hour, Vitharshan"), morning and evening briefings, battery warnings, optional water reminders. Quiet hours are respected.
- **Galaxy Watch app**: tap, speak, and hear the answer in Jarvis's voice on the watch

## 1. Install on the phone

1. Open the latest release on GitHub (Releases → newest "Jarvis build") and download **Jarvis-phone.apk**.
2. Open the file. If Android asks, allow your browser or Files app to "install unknown apps".
3. Open Jarvis and allow Microphone, Location and Notifications.

## 2. Add your Gemini key (free)

1. On any browser, go to **aistudio.google.com** and sign in with your Google account.
2. Tap **Get API key** → **Create API key**, then copy it.
3. In Jarvis, tap ⚙ → paste the key into **Gemini API key** → go back.

Optional: **Live web search** (news, scores, prices) needs billing turned on for that key in AI Studio. Your Google AI Pro plan includes monthly Cloud credits that can cover it.

## 3. Keep Jarvis awake (important on Samsung)

In Jarvis ⚙ → Permissions, grant everything, especially:
- **Display over other apps**: lets Jarvis open apps, alarms and calls from the background
- **Unrestricted battery**

Then go to phone **Settings → Battery → Background usage limits → Never sleeping apps → add Jarvis**.

After restarting the phone, open Jarvis once. Android only lets the microphone start from the app itself.

## 4. Install on the Galaxy Watch 7

The watch app uses the phone to think, so install the phone app first.

1. Watch: **Settings → About watch → Software information** → tap **Software version** 5 times to enable Developer options.
2. Watch: **Settings → Developer options** → turn on **ADB debugging** and **Wireless debugging**. Your phone and watch must be on the same Wi-Fi.
3. Phone: install an ADB installer app from the Play Store (for example *Bugjaeger* or *Wear Installer 2*).
4. Watch: in **Wireless debugging**, tap **Pair new device**. Enter the IP, port and code it shows into the installer app, then install **Jarvis-watch.apk**.
5. Tip: watch **Settings → Advanced features → Customize keys → Double press** → choose **Jarvis** for one-press access.

## Things to say

- "Hey Jarvis, remind me to call Amma at 6."
- "Will it rain this afternoon?"
- "Set an alarm for 5:30 tomorrow, weekdays."
- "Start a 10 minute timer."
- "WhatsApp Kasun that I'm running late."
- "Open Spotify." / "Turn on the flashlight." / "Navigate to Galle Face."
- "What's on my calendar today?"
- "Remember that I prefer tea over coffee."
- "Give me some advice for studying tonight."

## Building

GitHub Actions builds both APKs on every push to `main` and attaches them to a release.
The wake word models come from [openWakeWord](https://github.com/dscripka/openWakeWord) (Apache-2.0) and are downloaded during the build.

## Credits

- Wake word: openWakeWord "hey jarvis" model (Apache-2.0), run with ONNX Runtime
- Weather: [Open-Meteo](https://open-meteo.com) (CC BY 4.0)
- Fonts: Rajdhani and Orbitron (SIL Open Font License)
- No keys are stored in this repository. You paste API keys into the app on your phone. The app signing key is created by GitHub Actions and kept in its build cache (refreshed every 5 days), so new builds install over old ones. For a permanent key, add `KEYSTORE_B64` (base64 of a .jks file) and `KEYSTORE_PASSWORD` (alias `jarvis`) as repository secrets.
