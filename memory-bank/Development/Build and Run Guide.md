# Build, Run & Release Guide

> **System Home Standard:** All runtimes resolve their configuration/data root via `-Dsystem.home=<path>` (Desktop defaults to `~/.reveila/aegin-home`; Docker sandboxes pass `-Dsystem.home=<sandboxSystemHome>`). The legacy `REVEILA_HOME` environment variable and `-Dreveila.system.home` alias have been removed.

## 1. Aegin Desktop (Windows / macOS / Linux)

```powershell
# Run Aegin Desktop directly via Gradle
.\gradlew.bat :apps:Aegin:run

# Compile Desktop only
.\gradlew.bat :apps:Aegin:compileKotlinDesktop

# Build portable slim Windows distribution (apps\Aegin\build\distributions\aegin-windows-slim\Aegin.bat)
.\gradlew.bat :apps:Aegin:packageSlimWindowsDist

# Build native Windows .exe installer (apps\Aegin\build\compose\binaries\main\exe\)
.\gradlew.bat :apps:Aegin:packageExe
```

## 2. Aegin Android (Emulator, Debug APK & Google Play)

### Android Emulator (PowerShell)
```powershell
# List available AVDs
& "$env:LOCALAPPDATA\Android\Sdk\emulator\emulator.exe" -list-avds

# Start emulator detached (recommended: launch from your interactive terminal)
Start-Process "$env:LOCALAPPDATA\Android\Sdk\emulator\emulator.exe" -ArgumentList "-avd Pixel_9_Pro -gpu host"

# Cold boot if frozen
& "$env:LOCALAPPDATA\Android\Sdk\emulator\emulator.exe" -avd Pixel_9_Pro -no-snapshot-load
```

### Build & Install Debug APK
```powershell
.\gradlew.bat :apps:Aegin:compileDebugKotlinAndroid
.\gradlew.bat :apps:Aegin:installDebug

# Clean cold restart on emulator after reinstalling (avoids stale Compose surface)
adb -s emulator-5554 shell am start -S -n com.reveila.aegin.debug/com.reveila.aegin.MainActivity
```

### Publish to Google Play
Add release signing & service account keys to git-ignored `local.properties`:
```properties
aegin.keystore.file=path/to/aegin-release.jks
aegin.keystore.password=YOUR_STORE_PASSWORD
aegin.key.alias=YOUR_KEY_ALIAS
aegin.key.password=YOUR_KEY_PASSWORD
aegin.play.serviceAccountJson=path/to/play-service-account.json
```
Then publish:
```powershell
# Build & upload signed AAB to Play Console (internal track, draft)
.\gradlew.bat :apps:Aegin:publishReleaseBundle -PaeginVersionCode=2 -PaeginVersionName=1.0.1

# Or publish directly as completed
.\gradlew.bat :apps:Aegin:publishReleaseBundle -PaeginPlayTrack=internal -PaeginPlayReleaseStatus=COMPLETED
```
*(For GitHub Actions CI, store `AEGIN_KEYSTORE_BASE64`, `AEGIN_KEYSTORE_PASSWORD`, `AEGIN_KEY_ALIAS`, `AEGIN_KEY_PASSWORD`, and `AEGIN_PLAY_SERVICE_ACCOUNT_JSON` as repository secrets and push tag `aegin-vX.Y.Z`.)*

## 3. Aegin Web (WasmJS) & Headless Spring Server

```powershell
# Compile Aegin WasmJS target
.\gradlew.bat :apps:Aegin:compileKotlinWasmJs

# Build production Aegin WasmJS bundle (apps/Aegin/build/dist/wasmJs/productionExecutable)
.\gradlew.bat :apps:Aegin:wasmJsBrowserDistribution

# Build full Spring Boot server fat JAR with embedded Aegin WasmJS Web UI
.\gradlew.bat :spring:core:bootJar

# Fast backend-only compile (skips WasmJS bundling)
.\gradlew.bat :spring:core:compileJava -PskipWebUi=true
```

## 4. Verification & Tests

```powershell
# Core browser, workflow, and security unit tests
.\gradlew.bat :reveila:ext:jvmTest --tests "com.reveila.tools.browser.*"

# Desktop patch server & hardware tests
.\gradlew.bat :apps:Aegin:desktopTest --tests "com.reveila.aegin.updates.ClusterPatchServerTest"
```
