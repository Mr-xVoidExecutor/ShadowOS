# ShadowOS — OpenVoiceChanger Android Client

This repository contains a native Android shell for the original OpenVoiceChanger studio.

## Architecture

- The APK is the Android interface/client. It does not bundle the Python AI runtime or large RVC/ONNX models.
- Run the original OpenVoiceChanger Python backend and build its original React frontend. The original FastAPI application serves `frontend/dist` at `/` when that directory exists.
- The app loads that original studio URL in Android WebView. This preserves the original UI and uses the original `/api/*` routes and `/ws/audio` WebSocket without inventing a new protocol.
- The original React app performs live audio capture and playback with browser media APIs and AudioWorklet. Android grants WebView microphone permission and supports the original audio file picker/download flow.

## Real-time microphone requirement

For a remote server, use **HTTPS**. Android WebView only exposes microphone capture in a secure context. Plain HTTP on a remote LAN IP may load the UI but may not expose `navigator.mediaDevices.getUserMedia`. The app does not bypass TLS certificate errors.

The backend must be reachable from the phone and serve the built frontend at its root URL. Do not expose an unauthenticated model-management backend to the public internet. Use a trusted network and HTTPS reverse proxy.

## Build

Open the repository in Android Studio with JDK 17, sync Gradle, then run:

```bash
gradle :app:assembleDebug
```

The APK is generated at `app/build/outputs/apk/debug/app-debug.apk`.

GitHub Actions also builds a debug APK on pushes and manual workflow dispatch; download it from the workflow run's Artifacts section.

## Use

1. Start the original OpenVoiceChanger backend on a host reachable from the phone.
2. Build the original frontend using `cd frontend && npm ci && npm run build`.
3. Ensure `frontend/dist` exists before starting FastAPI, so the backend serves the studio at `/`.
4. Install the APK and enter the server URL, e.g. `https://voice.example.com`.
5. Grant microphone permission when prompted and use the original Realtime Studio controls.

## Scope and limitations

- AI inference remains on the original backend host; phone hardware does not run RVC/ONNX models in this client.
- Conversion speed depends on the server CPU/GPU, model and network.
- Keep the app in the foreground for reliable real-time audio. Background WebView microphone operation is not guaranteed.
- HTTP may work for viewing the UI, but remote microphone capture requires HTTPS.
- No original backend endpoint or WebSocket protocol has been modified.


## Native Android real-time audio path

The Android app now includes a native Kotlin audio client in:

- `audio/NativeAudioEngine.kt` — PCM16 native capture/playback primitives.
- `audio/NativeRealtimeVoiceClient.kt` — Android AudioRecord/AudioTrack + OkHttp WebSocket transport.
- The connection screen includes **NATIVE REAL-TIME VOICE** to open the native audio test screen.

The native client implements the original backend protocol from `backend/routers/websocket.py` and `backend/services/audio_processor.py`:

1. Connect to `/ws/audio` using WebSocket (HTTPS server URLs become WSS).
2. Send initial JSON config with `sample_rate=48000` and `chunk_size=4096`.
3. Send binary frames: little-endian uint32 sequence, little-endian uint32 reserved field, then float32 little-endian mono PCM samples.
4. Receive the same binary frame format, convert returned float32 samples to Android PCM16, and play through AudioTrack.
5. Receive JSON status messages from the backend.

### Native mode requirements and current limitations

- The Python OpenVoiceChanger backend must be running and reachable from the phone. A model must be loaded on the backend for AI voice conversion; without a model, the backend may return its DSP path / passthrough processing.
- For a remote server, use HTTPS/WSS with a valid TLS certificate. Plain HTTP/WS may be used only on a trusted local network; Android cleartext policy and network security settings may need to be adjusted on the device.
- Grant the Android microphone permission when prompted.
- Native real-time audio is currently foreground-only. Keep the app open while testing.
- The native client is an initial integration and needs device/server latency, audio-route, and long-duration testing. It does not run the RVC AI model on the phone; inference stays on the Python backend.

## ShadowOS Cloud VM Control Plane
### Android Dashboard cloud controls

The Android app includes a **Cloud VM** tab. Enter the ShadowOS API URL, instance ID, and bearer token once; the token is encrypted locally with Android Keystore (AES-GCM). From this tab the user can start Emuly device authorization, open the user approval link, poll until authorized, check guest status, start/stop the phone, open its browser display, and upload an APK to the guest. The bearer token is not hard-coded into the APK.

Build: `gradle :app:assembleDebug`. The current release line is versionCode 3 / versionName 2.1.0.


A KVM/libvirt control-plane service is available in [runtime/cloud-backend](runtime/cloud-backend/README.md). It provides authenticated per-user instance status/start/graceful-stop and APK installation into an already provisioned Android guest. It does not provision a cloud host or claim display/camera/microphone streaming is implemented. See the backend README for host requirements and current limitations.


## Virtual Camera (Android 16 guest)

ShadowOS now has a **vCamera** workspace and a pinned build workflow for the guest-side [xCam](https://github.com/hazbu/xCam) LibXposed module. Run [Build xCam Virtual Camera Module](.github/workflows/build-vcamera-module.yml), download the `ShadowOS-xCam-Android16-Module` artifact, extract `app-debug.apk`, then use the vCamera screen to upload it to the running cloud guest.

Installing xCam is not the same as activating it: system-wide Camera1/Camera2 hooks require guest root and a compatible Xposed framework. The current Emuly provider does not expose root/framework installation or system-image controls, so the app reports camera capability honestly and does not claim the hook is active. For a system-level Camera2/CameraX implementation, the documented long-term route is the AOSP Virtual Camera HAL integrated into a custom guest system image. See [runtime/vcamera/README.md](runtime/vcamera/README.md).
