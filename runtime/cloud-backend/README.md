# ShadowOS Cloud Backend — KVM Control Plane

This service is the first cloud-control-plane implementation for ShadowOS. It manages **pre-provisioned** libvirt domains on a Linux host with KVM and can install APKs into an Android guest after Android reports `sys.boot_completed=1`.

It is not a hosted VM provider and does not create compute resources or Android system images. A Linux/KVM server, pre-created Android guest domain, persistent guest disk, and reachable ADB endpoint are required.

## Implemented API

- `GET /healthz` — process health.
- `GET /readyz` — checks configuration and libvirt socket presence.
- `GET /api/v1/instances` — lists only instances owned by the authenticated user.
- `GET /api/v1/instances/{id}` — reports STOPPED, BOOTING, or ONLINE. ONLINE requires both a running libvirt domain and ADB `sys.boot_completed=1`.
- `POST /api/v1/instances/{id}/start` — starts the configured libvirt domain.
- `POST /api/v1/instances/{id}/stop` — requests graceful shutdown; it does not delete the persistent disk.
- `POST /api/v1/instances/{id}/apps` — installs an APK into an ONLINE guest, with a 512 MiB upload cap.
- `GET /api/v1/instances/{id}/stream` — explicitly returns 501 until authenticated display transport is implemented.

All instance routes require a bearer token. Instance ownership is checked server-side and unknown/other-user IDs return the same 404. Commands use argument arrays (never a shell), timeouts, and bounded error messages.

## Configure a KVM host

1. Provision a Linux host with hardware virtualization enabled, KVM, libvirt, QEMU, and a compatible Android guest image.
2. Create a libvirt domain for each user. Attach a persistent qcow2 disk and configure a private ADB endpoint reachable only from this backend host.
3. Copy `.env.example` to `.env`; generate long random bearer tokens and replace the example owner/domain/ADB values.
4. Start the service from this directory:

   ```bash
   docker compose up -d --build
   ```

5. Verify `GET /healthz` and `GET /readyz`. The latter must report `ready` and `libvirt_socket_present: true`.

Do not expose ADB (normally TCP 5555) publicly. Put the API behind HTTPS, firewall it to trusted ingress, rotate tokens, and use one isolated domain/disk per user. Do not put real tokens in Git.

## Android app integration

The app should call these routes over HTTPS with the user's bearer token. Treat ONLINE as the only state that enables guest actions. APK upload uses multipart field name `apk`. Stop is graceful and retains the VM disk.

## Not implemented / not claimed

- Cloud hosting, account registration, billing/quotas, automatic domain/image provisioning.
- Android 15 guest image creation or successful boot on a production KVM host.
- WebRTC/display streaming, touch forwarding, virtual camera, virtual microphone.
- App Vault UI integration and persistent-storage provisioning automation.

The API's ONLINE state is based on guest boot completion, not merely a QEMU PID. Display/camera/microphone capabilities remain false until their transports and guest devices are built and tested.

## CI

The repository workflow `.github/workflows/shadowos-cloud-backend-ci.yml` runs Python compilation and API authorization/lifecycle tests on changes to this directory.

The CI test command uses `python -m pytest` so the service package resolves consistently on GitHub-hosted runners.
