# Hands-free voice chat analysis and fix by Carbon

### 1. Poor Performance (UI Lag & 7–9s Dead Air)

* **`HomeScreen` exceeds Android ART's JIT compiler limit + 30 Hz full-screen recomposition**
  * **Evidence (`logcat` every ~35–50ms during Hands-Free):**
    `Method exceeds compiler instruction limit: 36846 in void HomeScreenKt.HomeScreen(...)`
  * **Where:** [HomeScreen.kt](file:///c:/IDE/Projects/Reveila-Suite/apps/Aegin/src/commonMain/kotlin/com/reveila/aegin/ui/screens/HomeScreen.kt#L216) (~4,300 lines in one `@Composable`) + `voiceRmsLevel` declared at top level ([HomeScreen.kt](file:///c:/IDE/Projects/Reveila-Suite/apps/Aegin/src/commonMain/kotlin/com/reveila/aegin/ui/screens/HomeScreen.kt#L350)) and read directly in `HomeScreen` ([HomeScreen.kt](file:///c:/IDE/Projects/Reveila-Suite/apps/Aegin/src/commonMain/kotlin/com/reveila/aegin/ui/screens/HomeScreen.kt#L4186)).
  * **Why it hurts:** Because `HomeScreen` compiles to 36,846 DEX instructions, Android ART refuses to JIT/AOT compile it and runs the entire screen in the **bytecode interpreter** on the UI thread. Updating `voiceRmsLevel` 15–30 times/sec during listening and barge-in forces 15–30 full-screen interpreted recompositions per second on `Looper.getMainLooper()`—starving `LaunchedEffect`, TTS, and STT callbacks. In your test, the backend returned the Montgomery weather answer at `01:21:29.944`, yet `LaunchedEffect` didn't start the barge-in monitor until **`01:21:37.388` (7.4s later)**.
* **Cloud LLM turns do not stream to TTS**
  * **Where:** [HomeScreen.kt](file:///c:/IDE/Projects/Reveila-Suite/apps/Aegin/src/commonMain/kotlin/com/reveila/aegin/ui/screens/HomeScreen.kt#L1677-L1730) & [PlatformEngineBridge.android.kt](file:///c:/IDE/Projects/Reveila-Suite/apps/Aegin/src/androidMain/kotlin/com/reveila/aegin/bridge/PlatformEngineBridge.android.kt#L1517-L1520).
  * **Why it hurts:** `streamPrompt()` only streams tokens when local `LlamaJniBridge` is used. Cloud providers (DeepSeek in your run) execute via blocking `askAgentInSpaceDetailed()`, causing **8.6s of silence** (`01:21:21.327` → `01:21:29.944`) before TTS even receives sentence #1.

---

### 2. Random Cutoffs (Both Aegin Cutting Off & User Cut Off Mid-Sentence)

* **Sherpa KWS self-triggers on Aegin's own voice over loudspeaker**
  * **Evidence (`01:22:38` → `01:22:44`):** At `01:22:38.607`, Aegin began speaking: *"I'm an AI **agent**... I don't **age** between sessions..."* Over loudspeaker (`headset=false`), at `01:22:44.435` KWS logged `KWS spotted wake word: Aegin` and **cut Aegin off mid-sentence**.
  * **Where:** [keywords.txt](file:///c:/IDE/Projects/Reveila-Suite/apps/Aegin/src/androidMain/assets/kws/keywords.txt#L5-L30) maps common English words—**`AGENT`** (`▁A G ENT :2.0 #0.22`), **`AGING`** (`▁A G ING`), **`AGAIN`** (`▁HE Y ▁AGAIN`), **`AGI`** (`▁A G I`), **`EDEN`**—to `@Aegin`/`@Aegi` with high boost (`:2.0`) and low threshold (`0.20`). Whenever Aegin speaks words like *"agent"* or *"again"* on loudspeaker, residual echo triggers false barge-in.
* **Android `OS SpeechRecognizer` is a one-shot voice-search API, not a continuous conversation stream**
  * **Evidence (`01:21:47.212`):** `E TraceManagerImpl: Trace onStartListening GoogleTTSRecognitionService timed out` (8 hung traces inside `com.google.android.tts`).
  * **Where:** [PlatformVoiceController.android.kt](file:///c:/IDE/Projects/Reveila-Suite/apps/Aegin/src/androidMain/kotlin/com/reveila/aegin/voice/PlatformVoiceController.android.kt#L397-L533).
  * **Why it hurts:** `com.google.android.tts` (PID `6929`) hosts *both* TTS and `SpeechRecognizer`. Rapidly cycling `startListening()` / `cancel()` / `speak()` every ~4.8s thrashes AudioFocus, plays start/stop chimes, creates **600–900ms deaf gaps** on every restart, and lets Google's SODA endpointing cut users off on brief mid-thought pauses (ignoring `EXTRA_SPEECH_INPUT_COMPLETE_SILENCE_LENGTH_MILLIS`).
* **Two Aegin installs fighting for `AudioFocus`**
  * Both `com.reveila.aegin` (PID `25633`) and `com.reveila.aegin.debug` (PID `26309`) were running concurrently on your phone, firing `AUDIOFOCUS_LOSS_TRANSIENT` against each other on every cycle.

---

### 3. Not Taking New Voice Prompts

* **No Conversational Follow-Up Window when `Wake: Aegin` is active**
  * **Evidence (`01:22:00` → `01:22:23`):** Right after Aegin finished asking *"Want the full daytime forecast for Thursday too?"* at `01:22:00.292`, you spoke three times:
    1. `01:22:05.906`: `"what's your name"` → **Ignored**
    2. `01:22:11.731`: `"what's your name"` → **Ignored**
    3. `01:22:18.192`: `"how many months does Ursa have"` → **Ignored**
  * **Where:** [HomeScreen.kt](file:///c:/IDE/Projects/Reveila-Suite/apps/Aegin/src/commonMain/kotlin/com/reveila/aegin/ui/screens/HomeScreen.kt#L1943-L1979). `handsFreeAwaitingFollowUpAfterWakeWord` resets to `false` immediately after one turn, forcing you to say `"Aegin"` again even 2 seconds after Aegin just finished speaking to you.
* **Barge-in → cold `SpeechRecognizer` handoff drops ~600ms of speech**
  * **Evidence (`01:22:44.435` → `01:22:45.008`):** After KWS triggered at `01:22:44.435`, releasing `AudioRecord`, binding `GoogleTTSRecognitionService`, and playing Google's start chime took **573ms** before SODA started capturing audio (`#handleStart` at `01:22:44.800`, chime finished `01:22:45.008`)—clipping everything spoken right after `"Aegin"` and ending in `ERROR_NO_MATCH` (`01:22:49.668`).
* **Google STT transcribes `"Aegin"` as `"bacon"` / `"Megan"` / `"taken"`**
  * **Evidence (`01:22:29.801` & `01:22:36.466`):** `OS STT candidates=[bacon how old are you, Aiken how old are you, taken...]`. None of `bacon`, `megan`, `taken`, `pagan`, `reagan` are in `wakeWordLeadingRegex` ([HandsFreeVoiceEngine.kt](file:///c:/IDE/Projects/Reveila-Suite/apps/Aegin/src/commonMain/kotlin/com/reveila/aegin/voice/HandsFreeVoiceEngine.kt#L465-L478)), so whenever SODA emits only 1 hypothesis, the prompt is rejected.

---

### How to Fix It Properly (Recommended Architecture)

1. **Replace the `OS SpeechRecognizer` restart loop with a Single Continuous `AudioRecord` Stream + Pre-Roll Ring Buffer + Neural VAD**
   * You *already* bundle `sherpa-onnx-1.13.8.aar` (which includes `Vad` / `SileroVadModelConfig` / `TenVadModelConfig` + `KeywordSpotter`) and native `whisper.cpp` (`libwhisper_jni.so`).
   * Keep **one persistent 16 kHz `AudioRecord`** (with hardware `AEC` + `NS`) open across the session with a **1.5s circular pre-roll buffer**:
     * **Zero** Google start/stop chimes, **zero** 600ms restart deaf windows, **zero** `AudioFocus` thrashing or `GoogleTTSRecognitionService` hangs.
     * When barge-in or wake-word fires, TTS stops immediately and the **same stream + pre-roll buffer** captures the entire utterance without dropping a single syllable after `"Aegin"`.
     * Use conversational end-of-turn VAD (`~1.3s` trailing silence after speech, plus short pre-roll padding) and transcribe locally via `whisper.cpp` (pre-loaded into RAM when Hands-Free starts so transcription takes ~250–450ms on S23 Ultra's Snapdragon 8 Gen 2) or cloud Whisper/STT.

2. **Extract a Dedicated `HandsFreeConversationController` + 20-Second Active Follow-Up Window**
   * Move the voice state machine out of `HomeScreen.kt` `LaunchedEffect`s into a standalone controller on its own coroutine dispatcher.
   * **Follow-Up Mode:** After Aegin finishes speaking any response, keep an **active conversation window open for 20 seconds** where follow-up prompts are accepted *directly* without repeating `"Aegin"`. Only return to wake-word standby after 20s of silence.

3. **Harden Loudspeaker KWS Against Self-Triggering**
   * Remove real English words (`AGENT`, `AGING`, `AGAIN`, `AGI`, `EDEN`) from [keywords.txt](file:///c:/IDE/Projects/Reveila-Suite/apps/Aegin/src/androidMain/assets/kws/keywords.txt).
   * While loudspeaker TTS is actively playing (`ttsAudioOutputActive && !isHeadset`), either require multi-syllable `"Hey Aegin"` / `"Hey Aegi"` (or apply a stricter KWS score/threshold) and suppress KWS matches when the currently spoken TTS sentence itself contains `"Aegin"`.

4. **Eliminate Main-Thread Recomposition Stalls & Cut Time-to-First-Word**
   * Split `HomeScreen` sub-sections (composer, hands-free card, dialogs, message list) into separate `@Composable` functions so `HomeScreen` drops well under ART's JIT limit (`< 10k` DEX instructions), and read `voiceRmsLevel` inside a leaf `Canvas` / `() -> Float` lambda so audio level updates cause **0 parent recompositions**.
   * Enable SSE token streaming for Cloud LLM providers (DeepSeek/OpenAI/Gemini) in Hands-Free mode and emit the first spoken clause after ~35 chars so Aegin starts speaking in **~1–1.5s** instead of waiting 8–9s for the entire reply.
