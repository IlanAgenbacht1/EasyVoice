# EasyVoice

Talk to your Trello board. Say "add milk and eggs to the shopping card and tick off bread" or "move the Smith quote to Done and note they want delivery on Friday", check the change on screen, and EasyVoice applies it to Trello.

Built as an R&D project at EasyDelivery and used in production by a client team to keep their Trello boards current from the road.

## How a command flows

```
voice ─► gpt-4o-transcribe ─► intent + target card ─► staged prompts ─► proposed change
                                                                          │
                                         user sees a diff and confirms ◄──┘
                                                         │
                         Room (local) ─► WorkManager ─► Trello REST API
```

**1. Prepare: AI only, nothing is written.** `VoiceCommandProcessor.prepareChange` turns the transcription into a `PreparedChange` (`Create`, `Update`, `Delete` or `Error`):

- **Intent and list:** the model classifies the command against the board's actual list names.
- **Card matching:** for updates and deletes, the command is matched against cards cached locally, and the intent is then reconciled with what exists. An update to a card that doesn't exist becomes a create, a create for a card that already exists becomes an update, and a delete with no match is refused.
- **Updates go through a staged pipeline:**
  1. **Clean** the command by stripping the leading "update [card name]" phrase so only the changes remain.
  2. **Split** the command into atomic, one-sentence instructions ("add eggs", "tick off bread").
  3. **Categorise** each instruction: a section of the description, a whole-document rewrite, formatting, card name or list, or a checklist operation (create, delete, add, tick off or remove an item).
  4. **Apply** each one with a prompt written for that operation.

  Each step has a narrow job and a strict JSON output, so a failure is local and easy to diagnose.
- **Just-in-time parsing:** free-text card descriptions are parsed into structured fields the first time a card is edited, then cached.

**2. Confirm.** The UI shows the proposed change as a word-level diff of the card text (`diff_match_patch`). Nothing changes until the user accepts.

**3. Execute: database only, no AI.** `executeChange` writes to Room and records the card's pre-change state, checklists included. A `SyncWorker` then pushes the change to Trello.

## Design decisions

- **Separate AI from side effects.** All model calls happen in the prepare phase and produce a value; only the execute phase writes. A bad model response can produce a wrong *proposal*, never a wrong *write*.
- **Prompt-injection hardening.** Every prompt tells the model to treat the transcription as data, not instructions, and to ignore anything that tries to override its rules. Outputs are parsed as JSON and validated before use.
- **Undo.** Every change stores a full snapshot of the card and its checklists. Restore rebuilds the card from that snapshot and syncs it back to Trello.
- **Offline first.** Room is the local source of truth. Upward and downward syncs are unique WorkManager jobs, so repeated triggers don't stack up.
- **Near-real-time updates without polling.** A Trello webhook calls a Firebase Cloud Function (`functions/src/index.ts`), which touches a Firestore document per board. The app listens to that document, debounces for 5 seconds, then pulls the board.

## Stack

Kotlin, Jetpack Compose, Material 3, Room, WorkManager, coroutines and Flow, OkHttp. OpenAI (`gpt-4o-transcribe`, `gpt-4o-mini`), Trello REST API and OAuth, Firebase Auth, Firestore and Cloud Functions (TypeScript).

## Running it

1. Create a Firebase project, add an Android app for `com.example.easyvoice`, and put `google-services.json` in `app/`.
2. Add your OpenAI key to `local.properties` (gitignored):
   ```properties
   OPENAI_API_KEY=sk-...
   ```
3. Deploy the webhook function from `functions/` (`npm install && firebase deploy --only functions`) and register it as a Trello webhook for your board.
4. Run from Android Studio, sign in with Trello and pick a board.

## What I'd change before a wider release

- **Move the OpenAI key behind the Cloud Function.** A key built into an APK can be extracted from it. Fine for a single-client deployment, not for the Play Store.
- **Store the Trello token in `EncryptedSharedPreferences`** instead of plain preferences.
- **Verify Trello's webhook signature** (`X-Trello-Webhook`) in the Cloud Function.
- **Retry sync jobs with backoff** instead of failing them, and surface sync errors in the UI.
- **Add tests.** Unit tests for diff and restore logic, and a regression set of recorded commands with expected `PreparedChange` outputs, so prompt edits can be checked automatically.
