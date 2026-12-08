# ShadowOS Runtime Integration Contract

This document describes the boundary between the ShadowOS dashboard/client and a future real Android guest runtime. It is a design contract, not an implemented cloud service.

## Current Vmers capability

The current Vmers app imports and validates a guest root filesystem and reports host/runtime prerequisites. It does not boot Android, render a guest display, forward guest touch/audio/camera, install guest APKs, or provide cloud compute. The app must remain in BOOT_BLOCKED until a real backend passes its readiness checks.

## Required runtime lifecycle

- STOPPED — no guest process or VM allocated.
- PREPARING — image validation, storage attachment, and VM allocation.
- BOOTING — guest kernel and Android init are starting.
- ONLINE — guest system_server, package manager, display service, and input transport are ready.
- STOPPING — guest is shutting down and persistent storage is being flushed.
- ERROR — startup failed; include a stable error code and logs.

A process PID, open socket, or successful execve() is not an ONLINE signal. The backend must return a readiness proof from inside the guest.

## Cloud deployment boundary

The Android app should be a dashboard and authenticated client. The cloud service must own VM scheduling and hardware-virtualization checks, per-user persistent guest disks, isolated APK installation, authenticated display/audio/input transport, guest camera and microphone virtual-device integration, quotas, idle shutdown, audit logs, and cleanup.

The phone must not upload another app's private data or attempt to read protected host app sandboxes. APK import is a package transfer, not a private-data clone.

## Suggested API lifecycle

- POST /api/v1/instances — allocate a guest from an approved image.
- GET /api/v1/instances/{id} — return state, readiness checks, and supported capabilities.
- POST /api/v1/instances/{id}/start — start or resume the guest.
- POST /api/v1/instances/{id}/stop — stop compute while retaining persistent storage.
- POST /api/v1/instances/{id}/apps — upload and install an APK in the guest.
- GET /api/v1/instances/{id}/stream — authenticated display/input session negotiation.

All endpoints require authenticated ownership checks. Never return access tokens in logs or UI diagnostics.

## Readiness requirements before ShadowOS enables App Vault

1. Guest Android reaches ONLINE and package manager responds.
2. A test APK installs and launches inside the guest.
3. Guest app data survives stop/start.
4. Display and touch transport work in both directions.
5. vCamera/vMic devices are visible to guest apps and pass controlled tests.
6. Host app private data remains isolated.

Until these checks pass, the dashboard should show the backend as unavailable rather than presenting demo controls as functional virtualization.

## Cloud control-plane integration

The first backend implementation lives in `runtime/cloud-backend/`. It exposes authenticated per-user instance status/start/graceful-stop and APK installation against pre-provisioned libvirt domains. The Android-side API client is `CloudVmClient.kt`; it requires HTTPS, a per-user bearer token, and a configured instance ID. Its methods must be called from an IO dispatcher.

This is a control-plane integration only. The client does not yet replace the Vmers local boot flow in MainActivity, and display streaming, touch, camera, microphone, cloud provisioning, and production Android guest readiness are not implemented. Do not enable App Vault guest actions until the backend reports ONLINE and the remaining readiness checks pass.
