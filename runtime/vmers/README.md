# Vmers — Android Guest Runtime Foundation

**Current status: diagnostic / integration foundation, not a bootable Android VM.**

This directory contains the Vmers runtime foundation sources, Gradle/CMake configuration, and integration documentation imported into ShadowOS. It is a focused source integration, not a complete mirror of every original Vmers UI/resource file. This source does **not** include a complete Android virtualization backend. It must not be described or used as a production Android 15 VM until a real guest runtime is integrated and verified.

## What this revision fixes

- Removes false-positive boot state: fork/execve or a JNI return is no longer treated as proof Android has booted.
- The native loader performs a fail-closed capability/ROM preflight and does not launch guest app_process64 directly on the host.
- The app no longer opens a blank guest display when the runtime backend refuses to start.
- ROM installation is validated against system/build.prop, system/bin/app_process64, and system/bin/linker64.
- The runtime design and verification limits are documented.

## Why the old launcher did not boot Android

Starting app_process64 is not equivalent to booting Android. A complete Android guest needs a compatible kernel/runtime environment, Android init, Binder and related kernel interfaces, service and HAL startup, APEX/runtime setup, storage and permission management, and a graphics/compositor path such as SurfaceFlinger plus a working display/HWC bridge. The old code only attempted to execute app_process64 with a small set of environment variables and then marked the process as running. It did not establish those dependencies.

## Current runtime behavior

The app can import and validate a ROM archive, inspect host capability indicators, and report why guest boot is blocked. It deliberately returns **not running** and does not launch the imported guest until a real backend is added. The SurfaceView is only a host surface placeholder; it is not a guest display renderer. Touch forwarding is disabled until a guest input service exists.

## Required backend

For ShadowOS Cloud, use a remote VM service running Android Emulator/QEMU on a host with hardware virtualization, with authenticated API/WebSocket transport and persistent per-user guest storage. A phone-only, no-server, non-root APK cannot provide persistent cloud CPU/GPU resources.

## Security notes

- Root mode is only a guest configuration preference; this diagnostic build does not grant root on the physical phone.
- Imported APKs and ROMs are untrusted input.
- No host private app data is copied into the guest.
- Never fabricate real device identifiers such as IMEI.
