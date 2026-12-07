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
