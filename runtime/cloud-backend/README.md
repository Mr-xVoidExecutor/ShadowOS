# ShadowOS Cloud Backend — KVM Control Plane

This service is ShadowOS's authenticated cloud control plane. It supports two providers:

- **Emuly (recommended free test provider):** controls an Android 16 emulator in the user's own GitHub Codespaces allowance through Emuly's documented API. It can list/status/start/stop the phone and install APKs with chunked uploads.
- **libvirt/KVM:** controls a pre-provisioned Android guest on a Linux KVM host.

Emuly is not an unlimited or always-on free server. GitHub Free includes a limited Codespaces allowance (Emuly currently estimates about 30 hours/month for its 4-core phone); stopped storage also consumes quota and retention applies. The user must approve Emuly's GitHub device sign-in and create a phone. This backend never creates a Codespace automatically.

## Implemented API

- `GET /healthz` — process health.
- `GET /readyz` — checks configuration and libvirt socket presence.
- `GET /api/v1/instances` — lists only instances owned by the authenticated user.
- `GET /api/v1/instances/{id}` — reports STOPPED, BOOTING, or ONLINE. Emuly mode requires Emuly's Android state to be ready; libvirt mode requires ADB `sys.boot_completed=1`.
- `POST /api/v1/instances/{id}/start` — starts the mapped Emuly phone or libvirt domain.
- `POST /api/v1/instances/{id}/stop` — stops the mapped phone/domain while retaining its guest state/storage.
- `POST /api/v1/instances/{id}/apps` — installs an uploaded APK. Emuly mode uses 4 MiB SHA-256-verified chunks; libvirt mode uses ADB.
- `GET /api/v1/instances/{id}/stream` — explicitly returns 501 until authenticated display transport is implemented.

All instance routes require a bearer token. Instance ownership is checked server-side and unknown/other-user IDs return the same 404. Commands use argument arrays (never a shell), timeouts, and bounded error messages.

## Configure Emuly (free Codespaces-backed Android test runtime)

1. Sign in at [Emuly](https://emuly.xyz) with GitHub and approve its `codespace` permission. The Emuly project documents that it does not request repository access.
2. Create one Android phone in Emuly yourself. Creating it consumes your GitHub Codespaces allowance. Wait until Android reports ready and copy its phone ID from the phone page/API.
3. Configure `SHADOWOS_PROVIDER=emuly`, `EMULY_BASE_URL=https://emuly.xyz`, and map the phone to a ShadowOS instance in `SHADOWOS_INSTANCES`. See `.env.example`.
4. Start the backend with the default Compose file (`docker compose up -d --build`). The Compose file mounts a persistent private volume at `/data` for the Emuly key.
5. Call `POST /api/v1/emuly/auth/start` with the ShadowOS bearer token. Open the returned `verification_url` and approve the GitHub sign-in. Then call `POST /api/v1/emuly/auth/{session_id}/poll` at the returned interval until it reports `authorized`.
6. The backend exchanges the device code, encrypts the resulting key with Fernet, and stores only ciphertext in PostgreSQL. The key is never returned to the client. Check `/readyz`, then use the authenticated ShadowOS instance routes.

### Render deployment and token durability

The repository's `render.yaml` Blueprint links the backend to the `shadowos-emuly-secrets` PostgreSQL database and generates `SHADOWOS_EMULY_ENCRYPTION_KEY` as a Render secret. The backend encrypts the Emuly agent key before writing it to PostgreSQL, so it survives web-service restarts and redeploys. The encryption key remains in Render environment secrets and must not be rotated unless the stored ciphertext is re-encrypted.

**Free-tier limitation:** Render Free PostgreSQL expires 30 days after creation, has no backups, and is deleted after the 14-day upgrade grace period. This is restart/redeploy-persistent storage, not permanent lifetime storage. Upgrade the database to a paid plan or export/migrate the secret before its expiry to retain it indefinitely.

The device-code and agent-key flow follows Emuly's public `POST /v1/agent/device` and `POST /v1/agent/device/token` endpoints. The Emuly key is not manually generated in the phone page and must never be sent in chat or committed to Git.

Emuly provides a browser URL for the phone, but this version does **not** embed its screen into ShadowOS's dashboard. The current ShadowOS API reports `display_stream=false`, `camera=false`, and `microphone=false`; vCamera/vMic are not implemented by this provider. Emuly's Android image is Android 16, not the project's earlier Android 15 target, and this integration does not establish guest root. It is a real cloud Android emulator for testing, not yet the final rooted ShadowOS virtual device.

## Configure a self-hosted KVM host

1. Provision a Linux host with hardware virtualization enabled, KVM, libvirt, QEMU, and a compatible Android guest image.
2. Create a libvirt domain for each user. Attach a persistent qcow2 disk and configure a private ADB endpoint reachable only from this backend host.
3. Copy `.env.example` to `.env`; generate long random bearer tokens and replace the example owner/domain/ADB values.
4. Start the service from this directory:

   ```bash
   docker compose -f compose.yaml -f compose.libvirt.yaml up -d --build
   ```

5. Verify `GET /healthz` and `GET /readyz`. The latter must report `ready` and `libvirt_socket_present: true`.

Do not expose ADB (normally TCP 5555) publicly. Put the API behind HTTPS, firewall it to trusted ingress, rotate tokens, and use one isolated domain/disk per user. Do not put real tokens in Git.

## Android app integration

The app should call these routes over HTTPS with the user's bearer token. Treat ONLINE as the only state that enables guest actions. APK upload uses multipart field name `apk`. Stop is graceful and retains the VM disk.

## Not implemented / not claimed

- Automatic Emuly account authorization or Codespace creation; the user must approve/sign in and create the phone.
- An embedded ShadowOS dashboard display/touch stream. Emuly's browser_url is returned as metadata only.
- Virtual camera and virtual microphone passthrough.
- Rooted Android 15 guest support on Emuly; Emuly currently runs Android 16.
- App Vault UI integration and persistent-storage provisioning automation.

The API's ONLINE state is based on guest boot completion, not merely a QEMU PID. Display/camera/microphone capabilities remain false until their transports and guest devices are built and tested.

## CI

The repository workflow `.github/workflows/shadowos-cloud-backend-ci.yml` runs Python compilation and API authorization/lifecycle tests on changes to this directory.

The CI test command uses `python -m pytest` so the service package resolves consistently on GitHub-hosted runners.
