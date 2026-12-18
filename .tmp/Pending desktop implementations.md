**1. "Not on desktop yet" items:**

| Item | Possible? | How and effort |
|---|---|---|
| **Wake-word spotter** (checked before any transcription) | Yes | The sherpa-onnx library we use on Android also runs on the JVM for Windows, macOS and Linux. The same model files and keyword list would work. A few hours of work. |
| **Neural voice detection** (the VAD toggle) | Yes | Same library, same 644 KB model. Small once the spotter is in. |
| **Voice interrupt while Aegin talks** | Yes, but the hardest | Desktops have no phone-style echo processing, so Aegin's voice would loop back into the mic. The route is the one I tried on Android: play Aegin's speech ourselves and cancel it from the mic with the vendored Speex canceller, rebuilt for Windows. It needs testing with real speakers. With a headset there's no echo, so a simple "headset" setting would work almost immediately. |
| **macOS and Linux listening** | Yes, with more work | Microphone capture and all the shared logic already work. They lack a built-in offline transcriber, so they'd use Whisper (a downloaded model) or a sherpa-onnx speech model. I can't test them here: this is a Windows machine. |

My suggested order is the wake-word spotter plus neural voice detection first (they're closely related and testable here), then a headset-mode interrupt, then full echo cancellation, then macOS and Linux.

**2. Updates:**

The two "yes" items from my feasibility table, the on-device wake-word spotter and neural voice detection, now work on Windows desktop the same way they do on Android. They pass automated tests on this machine, but I haven't run the desktop app by hand with a microphone.

**Wake-word spotter**
- It uses the official sherpa-onnx 1.13.8 JVM library and the same model files and keyword list as Android.
- With Wake on, the desktop transcribes nothing until it hears the wake word, so side conversations never reach the recognizer.
- In the test, "Let us grab lunch after the meeting" was ignored, and "Hey Aegin, what is the capital of Japan?" was caught and answered. Before this change, the side conversation was transcribed first and then thrown away.
- The model files are shared with the Android assets, so there's one copy. The desktop build copies them into the app and extracts them to `~/.aegin/models` on first use.

**Neural voice detection**
- This is the same Silero detector as on Android, and the **"VAD: Basic / Neural"** toggle now appears on desktop.
- The 644 KB model downloads on first use and is verified. The test downloaded it, loaded it, and ran the full flow successfully.
- It's saved as a setting and switches live, as on the phone.

**Interrupt claim:** desktop still can't interrupt Aegin by voice, because there's no echo cancellation yet. I added a separate "wake word can interrupt" capability, so the card no longer says "Say Aegin to interrupt" on desktop. Android behaves as before.

**Tests:** all 4 desktop tests pass, the shared voice tests (24) pass, and the Android build is unchanged and compiles.

**Limits**
- **Windows x64 only:** I bundled only that native library. macOS, Linux and Windows on ARM have official jars of the same release, so adding them is a small dependency change, but desktop listening only works on Windows today anyway.
- **Not tested by hand:** a real microphone and the full desktop UI, because this was done through automated tests.
- **Phone:** the build on your phone is unchanged since the confidence-line fix. The shared changes only touched capability checks, and the phone's behavior is the same. Say the word if you want a fresh install.
- **Not committed:** none of this is committed yet.

What's left for desktop is voice interrupt and macOS/Linux listening.