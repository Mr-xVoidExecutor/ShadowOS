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
4. Provision a durable PostgreSQL database (Supabase Postgres is supported). Use its session-pooler connection URI with SSL enabled; do not use Render Free Postgres for permanent credentials because Render Free Postgres expires after 30 days.
5. Set `DATABASE_URL` on the Render web service to the database URI and set `SHADOWOS_EMULY_ENCRYPTION_KEY` to a Fernet key generated once. Keep both as Render secrets. The backend creates the `shadowos_emuly_secrets` table on first readiness check.
6. Deploy the latest commit. Confirm `GET /readyz` reports `durable_token_storage_ready: true`.
7. From the ShadowOS app's **Cloud VM** tab, save the backend URL, instance ID and ShadowOS bearer token. Tap **START EMULY AUTHORIZATION**, open the returned verification link, and approve the GitHub device sign-in yourself. Return to the app and tap **I APPROVED — CHECK AUTHORIZATION** until it reports authorized.
8. The backend exchanges the device code, encrypts the resulting Emuly agent key with Fernet, writes only ciphertext to PostgreSQL, and reads it back to verify persistence. The Emuly key is never returned to the Android app. On restart/redeploy, the backend decrypts it from PostgreSQL.

### Render deployment and token durability

The repository's `render.yaml` expects an externally managed `DATABASE_URL` and generates `SHADOWOS_EMULY_ENCRYPTION_KEY` as a Render secret. Do not provision an expiring Render Free database for this secret. A Supabase free project is durable across Render restarts and deploys, but free-tier projects may pause after inactivity; resume the project if paused. For business-critical always-on persistence, use a paid database plan and backups.

The device-code and agent-key flow follows Emuly's public `POST /v1/agent/device` and `POST /v1/agent/device/token` endpoints. The Emuly key is not manually generated in the phone page and must never be sent in chat or committed to Git.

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
- vCamera/vMic and embedded display/touch transport; APK upload is available in the Cloud VM screen.

The API's ONLINE state is based on guest boot completion, not merely a QEMU PID. Display/camera/microphone capabilities remain false until their transports and guest devices are built and tested.

## CI

The repository workflow `.github/workflows/shadowos-cloud-backend-ci.yml` runs Python compilation and API authorization/lifecycle tests on changes to this directory.

The CI test command uses `python -m pytest` so the service package resolves consistently on GitHub-hosted runners.
