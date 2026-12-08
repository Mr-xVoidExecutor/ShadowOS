# Build / Verification Record

Revision: 1.1.0-diagnostic

Checks recorded for the source package:
- Native C++ engine compiled with g++ -std=c++20 -Wall -Wextra -Werror -pthread.
- Native smoke test intentionally exits with status 1 and prints BOOT BLOCKED; it does not spawn an Android guest or claim one is running.
- Host CMake configure/build and Kotlin core syntax/type checks were recorded by the package author.
- Android XML resources and manifest were parsed.

Not completed:
- Full Android APK build and device installation test.
- Android guest boot, guest display, touch, camera, microphone, and cloud runtime tests.

The source tree does not yet contain the full VM backend. These capabilities are not reported as working.

## Subsequent cloud-control-plane work

- A separate KVM/libvirt control-plane service was added under `runtime/cloud-backend/`.
- Six backend API tests were executed locally in the working environment and passed (authentication, tenant isolation, health, start, and graceful stop).
- The authenticated Android client source was added at `host_app/app/src/main/java/com/vmers/app/core/CloudVmClient.kt` and the Vmers Android workflow was updated to include it in the assembled upstream project.
- **The Android build has not yet been re-run after adding CloudVmClient.kt.** The earlier successful APK artifact predates this client addition.
- No KVM host/domain is provisioned or connected from this repository, so actual guest boot and remote deployment remain unverified.
