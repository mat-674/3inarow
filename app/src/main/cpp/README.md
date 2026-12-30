# Reusable native board core

`ryad_board.h` is the stable C ABI. It has no Android or allocation dependency and
can be linked from another game, a desktop simulator, or a test harness.

The AArch64 implementation in `ryad_board_arm64.S` scans an 8x8 byte board for
horizontal and vertical triples. `0xff` means an empty cell. `ryad_board.c`
contains the swap and first-move policy and calls the assembly primitive.

Android integration is opt-in because the repository can be built without an
installed NDK. Build an arm64 APK with:

```powershell
.\gradlew.bat assembleDebug '-Pryad.native=true'
```

The default build uses the Kotlin implementation. `NativeBoard.kt` detects the
native library at runtime and falls back without changing game behavior when the
library is absent or the device ABI is unsupported.
