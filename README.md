# Task AI for Android

A private Android assistant for the POCO F7. The home screen combines a soft aurora, a time-aware greeting and a live deadline brief. A menu gives access to chat, memory, hackathons and settings.

## Release 0.9.0

Light mode uses a pearl backdrop, apricot and blue blooms, translucent cards, and a glass bottom dock. Conversation scrolls to the latest sent prompt and leaves scrolling under user control while a reply appears. The Listening Orb animates while waiting; saved replies use still Listening avatars. New replies fade in word by word with a color trail inspired by [Expo Animated Streaming Text](https://github.com/rit3zh/expo-animated-streaming-text). This is a Compose display animation after the complete reply arrives. Android's reduced motion setting skips the reveal.

## Release 0.8.0

The default appearance is light mode, including for existing installs whose former default was dark. The aurora background now uses a native Compose image layer with a slow, low-amplitude drift instead of starting an Android WebView and WebGL/React runtime on Home. This removes the extra rendering stack from page transitions while keeping the soft cyan/pink atmospheric look. Page changes use a short 190 ms fade, and cold launch gets a brief, translucent glass-wave sweep; the screen is usable during the animation. Both animations honor Android's system animation setting. The Composing Orb keeps its own particle animation and does not rotate as a 3D object.

This is a release APK for device checking. POCO-specific scrolling, keyboard, thermal and animation smoothness still need hands-on verification.

## Release 0.7.1

Home retains the original animated Composing Orb particle animation without applying a 3D rotation.

## Release 0.7.0

Home keeps the React Bits aurora background and a fixed Composing orb. Chat uses the larger transparent Thinking Orb without a circular badge. The composer can attach up to five images in one Gemini analysis request; images are resized and compressed before upload and are not saved as local attachments. Memory includes an optional profile setup: the user-provided response is sent to Gemini only after tapping **Prepare my memory**, extracted profile notes are stored encrypted on-device, and those profile notes are included in later Gemini chats. Other saved memories and plans remain excluded unless the Settings switch is enabled. Profile notes can be reviewed and deleted from Memory.

## Release 0.6.0

Choose a photo in the message composer to ask Gemini to describe it. When Gemini recognizes a datesheet, assignment or hackathon notice, it extracts only visible dates into an editable review. Save to create local deadline reminders. A **Remember** action saves a selected assistant answer into encrypted local memory. Importing a photo directly from the deadlines editor uses the same Gemini image analysis. PDF and text import stay on-device.

The Home screen centers a continuously animated Composing orb with a gentle cyan and pink halo. The hamburger opens a rounded material bottom sheet with labeled destinations. Chat and Memory use glass gradient buttons. The chosen orb rotates slowly in 3D and follows the user's Android reduced-animation setting.

Gemini receives the photo for analysis. Local deadline records are saved only after review. Images are downscaled and converted to JPEG before sending and are not saved as database attachments.

## Release 0.5.0

Open-ended chat and voice read-aloud use the Gemini API. No model weights or API key are packaged. In **Settings → Add Gemini key**, enter a key you own. Task AI encrypts it using AES-GCM with an Android Keystore key and stores the ciphertext in the app's private DataStore. The supplied chat key appeared in the conversation and should be revoked and replaced in Google AI Studio before entering a replacement here. Never share the replacement key.

The chat calls `gemini-3.1-flash-lite:generateContent` over HTTPS, sends only recent turns, caps the prompt and reply size, and reports unavailable-key, quota and network errors. Saved notes and upcoming plans remain local unless **Share saved memories and plans with Gemini** is enabled. Task and date commands, reminders and app launches are handled locally before the Gemini call. An Android speech recognizer can dictate into the composer. Reply playback uses installed Android TTS by default. The optional **Gemini read-aloud** switch uses `gemini-3.8-flash-lite-tts` with the Kore voice, sends that reply text to Google, and uses the same API key and quota. Gemini API terms and billing apply.

The legacy Gemma and Qwen inference libraries have been removed from the app. On first launch after upgrade, the old private model files are deleted asynchronously. Local encrypted memory, tasks and reminder data stay on the device. Network permission is enabled for explicit Gemini API calls and the user-requested Devfolio browser link.

## Release 0.4.1

Home renders the React Bits JS-CSS Aurora in a transparent, offline Android WebView behind the native controls. The shader uses white, silver-grey and white stops, with a 600 CSS-pixel canvas. Other screens keep their cyan and pink backgrounds. When Android animations are disabled the Home shader pauses. Leaving Home or backgrounding the activity releases the WebView. Devices without WebGL2 display the native gradient underneath.

The exact JSX and CSS from https://reactbits.dev/r/Aurora-JS-CSS.json are in `aurora/src/components`. The registry item declares no additional dependencies. The embedded React host uses npm's locked React and React DOM versions. To rebuild its checked-in Android asset, run `npm ci && npm run build` inside `aurora`, then build the APK as usual. A standard Gradle build uses the bundled HTML directly. Component and runtime license notices are included in the APK.

## Release 0.4.0

Open **Add datesheet or deadline** to paste one exam, assignment or registration deadline per line, or import a photo, PDF (up to twelve pages) or text file. Bundled Latin-script OCR runs offline. Review each extracted title and future date, correct errors in the editor and press Save. Use Indian numeric dates with four-digit years, ISO dates or English month names. An omitted time defaults to 9 AM. For example, enter `DBMS assignment in one month`, or `CodeFest 18/12/2026 5pm | Event 21/12/2026 · Overnight · ₹50k`. Android’s Share menu accepts text and links. Add the registration date yourself when sharing a bare link.

Saved deadlines generate alerts ten, five, two and one calendar days before, at 9 AM, and again at the deadline time. Past stages are skipped. Delivery uses Android inexact alarms. **Done**, **Registered** and **Skip** stop the remaining alerts. A matching chat message such as “DBMS assignment ho gaya” also closes an item. The brief retains completed entries in its expanded list. The Room database migrates the previous version in place. Repeated imports of the same type, exact title and due time are deduplicated.

**Explore hackathons** opens Devfolio in the browser on demand. Save registration deadlines and supplied event details locally. The expanded brief compares an event date entered after the vertical bar with saved exam dates. This release does not crawl event sites or verify prize details.

## First run on POCO F7

1. Open Settings and add a Gemini API key you control. The key shared in the conversation should be revoked in Google AI Studio. Enter a replacement only in the app.
2. Try an open-ended question in Hindi or English. Chat sends the latest question and recent conversation turns to Gemini. The saved-notes switch starts off. Enable it only if you want saved memories and plans included.
3. Tap the microphone to dictate. Reply **Read aloud** uses the phone TTS by default. To use Gemini TTS, enable it in Settings. This sends the selected reply text to Google and can use API quota.
4. Task and reminder commands, datesheets and app launches stay on-device. Test reminders with notification permission and HyperOS battery settings.
5. Use **Help Task AI know you** in Memory only if you want to share a short profile response with Gemini; generated profile notes are stored encrypted on-device and included with future Gemini chat requests. Other saved memories and plans need the separate Settings switch.


## Release 0.3.0

The home, conversation, header and composer use dotted Thinking Orbs. Choose among all nine animations in Settings → Orb animation. The choice is saved on this phone. The launcher icon uses a static Searching globe. Soft cyan and pink aurora curtains move slowly behind the UI in day and night palettes. When Android animations are disabled, the aurora and particles display a still frame.

The two size presets and geometry come from Jakub Antalik’s MIT-licensed thinking-orbs at commit `de85557ca220332586d070d8788c0e1d6e877a0d`. The APK includes the original license in `assets/licenses/thinking-orbs.txt`. Native Canvas draws depth-sorted points and lines sampled at 30 fps. A short blended overlap joins each four-second loop. Rebuild geometry with Node 24 and `node tools/generate-orbs.mjs /path/to/upstream-checkout`. The Android build uses the included assets offline.

## Earlier release 0.2.0

Install the signed arm64 APK over the 0.1.0 device-check build. Both use the same application ID and checking certificate.  Use the sun or moon button in the top bar to change the entire app theme. The selection persists in DataStore. Typing feedback follows the user's keyboard settings. Sending a message requests a single system haptic.

## First run on POCO F7

1. Try **Open Chat GPT**, **Chat GPT kholo**, **चैट जीपीटी खोलो** or just the installed app's label. After review, an unambiguous exact match opens directly. For partial or ambiguous matches, choose an installed launcher activity. The picker ignores spacing, case and punctuation. Commands run locally before model inference.
2. For general chat, open **Settings → Download Qwen3**. Your browser downloads **Qwen3-1.7B_dynamic_wi4b32_afp32.litertlm** (977,184,032 bytes). Return to **Settings → Import model** and select it. Allow about 3 GB free for the download, private model and generated inference cache. The app checks SHA-256 before enabling the recommended model. First use initializes the CPU engine.
3. Enable airplane mode and ask a question, then a follow-up. The CPU backend uses four threads and a 2,048-token context, with recent messages and optional saved memories. Existing MediaPipe Gemma installations and imports from 0.1.0 remain supported.
4. Save a task, set a reminder and grant notification permission. Test **Done** and **Snooze 10 min** with the screen locked. Try **Alarm at 7:00 am**, confirm and finish in the phone's Clock app.
5. Save a memory and reopen the app. Memory recall can be disabled in Settings. Clearing chat and forgetting a saved memory are separate actions.

Model file: https://huggingface.co/litert-community/Qwen3-1.7B/blob/main/Qwen3-1.7B_dynamic_wi4b32_afp32.litertlm

Expected SHA-256: `2a72330b504a6596d53a2c00923c57173b10f1b83e6a541213ffec08d1fc5de8`. No model weights are bundled. App text, tasks, memories and prompts remain local. The model download opens a browser only on request.

## Building and signing

Open this directory in Android Studio with a JDK 17 Gradle runtime, Android platform 35 and Build Tools 35.0.0. The project includes the Gradle 8.13 wrapper.

```sh
./gradlew :domain:test :app:testReleaseUnitTest :app:assembleDebug
./gradlew :app:connectedDebugAndroidTest
```

The connected test requires an attached arm64 Android device. Debug and release use the same package name. For development on a phone already running the provided APK, use another device/profile or handle the signing-key difference before installation. Uninstalling removes local data.

For a release you control, set `TASKAI_KEYSTORE` to the absolute path to your signing keystore and set `TASKAI_STORE_PASSWORD`, `TASKAI_KEY_ALIAS` and `TASKAI_KEY_PASSWORD` in the build environment. Then run:

```sh
./gradlew :domain:test :app:assembleRelease
```

Output: `app/build/outputs/apk/release/`. With no signing environment, the release artifact is unsigned. The delivered APK uses a dedicated device-testing certificate. Keep your own release keystore for future updates.

## Architecture and data

- **domain** contains pure Kotlin command parsing, scheduling arithmetic and its JVM tests.
- **app** contains Compose Material 3 screens, the activity and its lifecycle-aware ViewModel, the Room and Keystore storage layer, the Gemini API client and notification workers and receivers. DataStore retains the encrypted Gemini key and the opt-in context and voice preferences.
- Chat, memory and task/reminder text are encrypted with AES-GCM using a non-exportable Android Keystore key. IDs, record types, reminder times and completion state are ordinary Room metadata. The Gemini key is encrypted with the Android Keystore AES-GCM key. Android backup is disabled. Uninstalling or clearing app storage removes local data.
- Gemini output can propose a narrowly defined action. The UI previews the title and time, and requires confirmation. App launches use installed launcher activities. The app does not execute shell commands. Gemini requests use HTTPS when the user sends open-ended chats or chooses Gemini voice playback.
- Reminder broadcasts enqueue a WorkManager delivery job. The app restores pending alarms after boot, app update and startup. A stale snooze cannot overwrite an updated deadline. Android force-stop, denied notification permission, channel settings and OEM background restrictions affect delivery.
- Sources of truth are Room for assistant data and the device Clock for alarms. Clock changes made outside Task AI are managed in Clock.

## Physical-device checks before wider distribution

On the target POCO, check text scaling, keyboard and gesture insets, Gemini key setup, network errors, first-answer latency, follow-up quality and reply playback. Test reminders while locked, with Battery Saver, after reboot/unlock, after notification permission changes and after returning from Android Settings. Confirm clock handoff, alarm ringing and launcher visibility under your HyperOS configuration. Test that saved memories remain local while the Gemini context switch is off. The first release is intended for device evaluation.

## Verification

Run the JVM parser/matching tests and the Robolectric theme/navigation smoke test with the commands above. Connected Android tests cover the task editor, Keystore and reminder updates. Test POCO-specific IME and haptic behavior, thermal performance, alarm ringing and reminder delivery in Doze and after reboot on the handset. Device performance is unmeasured.

## Offline commands in 0.10.10

Chat and Voice Island share the same command resolver. After setting a Task AI alarm,
say “Nahi, 6:30 kar do” to inherit the previous alarm's date and AM/PM, or
“Cancel that alarm” to prepare cancellation. “Usko aadha ghanta baad kar do” moves
the alarm 30 minutes later. Chat shows the existing and proposed times before saving.
With multiple alarms, the last confirmed alarm is available as context for ten minutes.
When the target is unclear, use Aaj ka Brief to inspect your upcoming alarms.
This applies to alarms created and managed by Task AI.

“Search GTA 6 on YouTube” prepares a YouTube search. Confirm to open the installed
app when it can handle the search URL, with a web fallback. Command parsing runs
offline. YouTube needs connectivity to load results. Voice input can use the
downloadable Whisper model. Voice Island directs edits, cancellations and searches
to Chat for review.

The optional [Python training experiment](tools/command_training/README.md) runs on
a laptop and has its own starter dataset and evaluation split. Its output is
independent of the app's Kotlin action router.
