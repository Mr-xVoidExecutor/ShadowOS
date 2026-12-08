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
