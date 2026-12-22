# PocketPilot 2.5.0 | Android debug pilot

PocketPilot takes a spoken or typed goal, checks what is visible on the phone, and uses Android tools to work through the task. The priorities are understanding unfamiliar requests, verifying changes and keeping common actions fast.

[Previous development history through 1.5](PROJECT_STATUS_1.5.md)

## Build checks

The debug build succeeded. All 80 unit tests passed with zero skipped. APK signature verification passed. Android lint reported 0 errors, 86 warnings, 1 hint. The Galaxy M52 was updated in place to 2.5.0. See [device results](DEVICE_TEST_2.5.md) for the first live session.

## One combined release

| Milestone | Implementation | Boundary |
|---|---|---|
| 2.0 Goal execution | Use the floating Mic or type a request and tap **Run with agent**. The agent can open apps, use Android intents, tap, type, swipe in four directions and navigate across screens. | Up to 12 decisions per task. The ordinary review arrow still opens the command preview. |
| 2.1 Screen understanding | Android Accessibility supplies ranked controls. Visual requests, sparse screens or a failed tap can trigger one screenshot and local ML Kit OCR or optional cloud vision. | A proposed image point must match a single small clickable control and requires approval. No blind coordinate taps. |
| 2.2 Conversation | Up to three recent turns inform related follow-ups. Selected cross-app tasks retain a short extract of the previous screen during the task. | Session only, expires after three minutes of inactivity on the next request. Stop clears it. English reference cues are heuristic. |
| 2.3 Verification | Checks app identity, edited text, toggle state and changes after actions. A failed eligible step can trigger one different AI attempt. Repeated state and action pairs stop the agent. | Generic navigation still uses screen changes as evidence. App handoff does not prove delivery. Long drafts beyond the 120-character snapshot limit can remain unverified. |
| 2.4 Efficiency | Local commands and unambiguous toggles avoid cloud planning. The model sees relevant app names, three recent steps and a compact control list. Selected controls provide up to 32 session-only navigation hints. | Hints require matching app, label and resource ID. No persistent recording of navigation. |
| 2.5 Pilot checks | Unit tests cover synthetic screens, chat drafts, incorrect recipients, ambiguous targets, recovery, memory and gestures. Timing logs support separate planning, first decision and task measurements. | Initial phone checks are recorded below the build summary in the linked device report. |

## First phone session

1. Update in place with the debug APK. If Android rejects the signing identity, stop and preserve the existing app data.
2. Check the chosen AI provider in Settings. Enable the overlay, microphone and PocketPilot accessibility service. Start in **Show** mode to inspect suggestions.
3. Use **Skydive Bar** for commands about the active screen. For typed tasks, **Run with agent** backgrounds PocketPilot and targets the previous app. Tap the status text to expand it. Stop with the square button.
4. Use **Do** on non-sensitive test screens. Enable **Confirm every Do step** for the first pass. Check the target before approving. Avoid real payments, deletion and private conversations.

The model may receive screen text, OCR output, recent user requests and relevant app names. **Cloud screen vision** defaults off. Enabling it also permits sending full screenshots to the chosen provider. Redaction and sensitive-field detection are partial. Keep private content off screen. Provider usage and costs depend on the configured account.

## Short acceptance pass

| Task | Expected evidence |
|---|---|
| Open Notes and create a draft titled Pilot test | Correct app, correct editor, matching visible text |
| Open Snapchat and find a test contact | Search results or a clear stop, no message sent |
| Open WhatsApp and open a test contact chat, say hello | Correct header and draft. No Send tap |
| Like this video on a test account | Confirm target first. A repeat must leave the liked state intact |
| Summarize this screen, then save that summary in a note | Answer refers to visible content. Check the saved note |
| Change screens during confirmation, then press Stop | No stale tap or repeated action |

Record incorrect results, early stops and completion separately. A fast wrong answer is a failed task.

## Latency

Run from the project folder after connecting ADB and collecting one test session.

~~~powershell
adb logcat -d -s PocketPilotTiming:D | .\Measure-Agent.ps1
~~~

The script reports nearest-rank p50 and p95. Use a fresh log interval for comparisons. With fewer than 20 readings, p95 is the slowest reading. The targets are below 1,200 ms for end of speech to preview, 1,500 ms for a simple AI decision, 3,000 ms for vision and 8 seconds for five steps.

- **voice_decision_ms** starts at Android's end callback or cloud recording cutoff and stops at the first planner result. It omits silence before cutoff and rendering. It is a proxy for voice latency.
- **planning_ms** measures the planner call. Screenshot and OCR time occur before that call.
- **agent_ms** measures the goal loop after transcription, excluding confirmation waits. Includes failed or interrupted attempts. Check the actual result alongside the numbers.

## Developer notes

Use JDK 17, Android SDK 36 and the Gradle wrapper. Package `app.pocketpilot` uses version code 25 and minimum SDK 28.

~~~powershell
.\gradlew.bat :app:testDebugUnitTest :app:assembleDebug :app:lintDebug
~~~

The main files under `app/src/main/java/app/pocketpilot` are PilotService (execution), SkydivePlanner (routing and model protocol), GoalSession (memory and grounding), PilotAccessibilityService (screen and input), OutcomeVerifier (checks), LiveVoiceListener (speech) and PilotUI (settings and entry points).
