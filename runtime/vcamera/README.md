# ShadowOS Virtual Camera integration

## Selected implementation

ShadowOS keeps Emuly as the cloud Android provider and builds the xCam LibXposed module as a separate guest-side APK. The xCam source is pinned in the build workflow to commit `c0a8b1d71068e2b2c3a7817b7e89dbff82e826b4` from [hazbu/xCam](https://github.com/hazbu/xCam), under GPL-3.0. ShadowOS does not copy or relicense its source.

The Android 16 guest is the target. xCam's current README advertises Android 9–16 support and Camera1/Camera2 interception, video/image input, transforms and capture paths. These are upstream project claims, not ShadowOS test results. The module must be enabled in a compatible guest-side Xposed framework before its hooks can run.

## Build the module

Run the GitHub Actions workflow **Build xCam Virtual Camera Module**:

- [Open the workflow](../../actions/workflows/build-vcamera-module.yml)
- Download the artifact named `ShadowOS-xCam-Android16-Module`.
- Extract `app-debug.apk` from the artifact.

The workflow builds the upstream source at a fixed commit so builds do not silently follow upstream changes. The workflow installs the SDK directly with the runner's preinstalled command-line tools; it intentionally avoids the deprecated SDK Manager `tools` package. It uses the upstream Gradle wrapper configuration (Gradle 9.5.0), Java 17 and Android SDK 36 (the Android 16 API level). The upstream Gradle file currently declares compile SDK 37, so CI applies a build-only compile SDK override to 36; the pinned source itself is not modified or redistributed in ShadowOS.

## Install into Emuly

1. Start the Emuly Android phone and wait until its Android guest is ready.
2. In ShadowOS, open **vCamera** and choose **INSTALL xCam APK**.
3. Select the extracted `app-debug.apk`. ShadowOS uploads it to the configured cloud instance using the existing authenticated APK-install endpoint.
4. This only installs the module package. It does not enable hooks by itself.
5. A rooted guest with a compatible LSPosed/Vector/LibXposed provider is required for system-wide activation. Enable xCam in that framework and reboot the guest if the framework requests it.
6. Select a local video/image in xCam, then test with a camera app you own or a test app. Confirm preview, still capture and video recording separately.

## Hard compatibility gate — current Emuly

The current Emuly integration exposes start/stop and APK installation. It does **not** expose guest root, boot-image patching, system partition writes, Xposed installation, or a camera/display transport. The current provider capability response reports camera passthrough as unavailable. Therefore:

- APK upload/install can be attempted when ShadowOS cloud credentials and instance mapping are configured.
- xCam will remain inactive unless the guest independently has root plus a compatible Xposed framework.
- No code in the ShadowOS host APK can grant root inside Emuly or bypass Android's camera permission/HAL boundary.
- We do not report virtual camera as operational until an actual guest camera client confirms injected frames through Camera2 and Camera1.
- If Emuly does not permit guest root/framework installation, the next viable target is a self-hosted rooted Android 15/16 emulator image where the owner controls the system image and boot process. That requires a KVM-capable Linux host; it cannot be provided by the current Emuly API alone.

## AOSP system-camera route

For a production system camera visible through Camera2/CameraX/NDK/Camera1 without per-app hooks, use the [AOSP Virtual Camera HAL](https://android.googlesource.com/platform/frameworks/av/+/main/services/camera/virtualcamera/). It consists of the Camera HAL service, VirtualDeviceManager integration, a privileged virtual-camera owner/producer and consumer apps. It supports YUV/JPEG streams but currently documents missing automatic 3A (AWB/AE/AF) and flash/torch.

This is a guest system-image integration, not an ordinary APK feature. The HAL, VINTF declaration, init service, SELinux policy and producer must be integrated into a buildable Android guest image and tested with camera CTS/VTS. The current Emuly API does not provide those controls, so this path is documented but not falsely marked complete.

## Security and use

Use only media you own or have permission to use. Test with applications/accounts you control and respect app policies. xCam is GPL-3.0; see its upstream LICENSE and repository for its complete notices and source.
