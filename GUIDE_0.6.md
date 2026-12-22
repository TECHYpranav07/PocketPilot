# PocketPilot 0.6.0 · Android pilot

Open **PocketPilot** and type a command, or tap the microphone and wait for **Listening**. Tap the arrow to review typed text. You can also enter just an installed app name. If the transcription is off, edit it or tap an alternate reading. Every action has a confirmation button. A timer or alarm can start as soon as Clock opens.

## Quick tour

| What you want | Try this |
|---|---|
| Open an app | open Camera |
| Save a note on the phone | note Buy milk after class |
| Get a local notification | remind me in ten minutes to stretch |
| Prepare a one-hour calendar draft | event tomorrow at 9 am Study group |
| Look up an address | map Hyderabad |
| Search the web | search train timetable |
| Prepare a phone call | call 5550100 |
| Prepare an SMS | text 5550100 On my way |
| Prepare a WhatsApp message | whatsapp 15550100 Hello |
| Prepare an email | email name@example.com Meeting notes |
| Set a timer | set a timer for twelve minutes |
| Set an alarm | set an alarm for seven am |
| Find a document | files |
| Copy text | copy Bring a charger |
| Share text | share Lunch at noon |
| Translate text into English | translate नमस्ते |
| Prepare a cloud question | ask Explain why the sky is blue |
| Review the last action again | repeat |

Numbers and email addresses above are examples. Substitute your own when drafting. Type recipient addresses and use international digits for WhatsApp. Check speech transcripts, dates, numbers and app names. Tap a field to correct it and submit again.

**Pilot** shows local previews. Pin a command with the pin icon. For an unfamiliar app name, select a matching installed application. The app remembers successful selections. Tap the selected name to change it. Timers use one whole unit up to 24 hours. Alarms take a whole hour and AM or PM. Calendar input accepts today, tomorrow or YYYY-MM-DD followed by a time and title. Android controls reminder delivery and may delay it. Use Clock when exact timing matters.

**Scan** accepts one screenshot or plain text through Android Share. Choose a screenshot directly or paste text. Review the editable extraction. Dates work best in YYYY-MM-DD format with an explicit time. Label a place “Location” or “Address” followed by a colon. For multi-event screenshots, edit down to one event at a time. A suggested action opens a separate preview. Shared content cannot initiate commands on its own.

**Library** contains notes, pending reminders, file bookmarks, named routines and optional history. The Android file picker limits access to files you choose. Removing a bookmark releases its saved access. To create a routine, choose a name such as “study time” and enter “note Start revision and then timer 25 minutes”. Up to six steps run in order with confirmation at each step. Return from any external app to review the next step.

**Settings** offers a floating button. Grant overlay access, then enable the button. Hold the button to close it. Conversation mode listens again after local saves, reminders and copies.

## Online voice

Connect to Wi-Fi or mobile data. Choose en-IN for Indian English, en-US for US English, or hi-IN for Hindi. Tap the microphone and wait for Listening. The phone’s Android speech service receives your speech and may send audio to the cloud. Recognition requires a validated connection. The provider chooses how it processes the request. PocketPilot stores no audio. The offline wake phrase and replay tool are retired in this version.

Typing, local command matching and screenshot recognition still work without internet. Try “Camera”, “Open Camera”, “Take a note Buy milk” and “Set a timer for twelve minutes”. For unrecognized text, edit the words or choose Save as note or Search web. Language support for actions depends on the command rules and can be narrower than dictation.


## Final phone check

1. Install the debug APK over the existing PocketPilot build and open it. If Android reports a signing conflict, preserve any existing data before changing installations.
2. Test a note, a timer preview and an app launch. Check the actual displayed duration and app. Cancel the preview to avoid creating a real timer.
3. Try one screenshot with a future date and location. Check the extracted details. Cancel or discard the calendar draft when done.
4. Create a two-step routine. Confirm one step and cancel the next. Reopen the app and check the Library.
5. Speak three commands while connected. Check each transcript and preview before confirming. Debug preview timings begin at the speech provider’s endpoint callback and exclude its silence detection time.

## Build from source

Use JDK 17, Android SDK Platform 36 and Android Studio. Open the extracted PocketPilot directory. Gradle downloads dependencies on first sync. The OCR models are bundled for on-device use.

~~~powershell
.\gradlew.bat :app:testDebugUnitTest :app:lintDebug :app:assembleDebug
~~~

Find the debug APK under app/build/outputs/apk/debug. The package name is app.pocketpilot and the minimum Android version is 9. The source archive excludes build output, caches and signing keys.

### Components

- MainActivity and PilotUI handle permissions, previews, sharing and navigation.
- PilotState manages command queues, local settings, voice jobs and the short benchmark.
- Commands, ClockCommand and TimerCommand validate text and speech transcripts.
- OnlineVoice uses the active Android speech service for live transcription.
- ScreenReader uses bundled [ML Kit text recognition](https://developers.google.com/ml-kit/vision/text-recognition/v2/android) for Latin and Devanagari scripts.
- Platform and PilotService connect Android intents, notifications, the floating shortcut and wake listening.

