# Just Three in a Row

[Русский](docs/game.ru.md) · [Latest release](https://github.com/mat-674/3inarow/releases/latest) · [Release guide](docs/releasing.md)

An offline match-three game for **Android 8.0 and up**. No ads, purchases, timers or accounts. Six shapes, an 8×8 board, and as much time as you want to plan the next swap.

<p>
  <img src="docs/images/light.webp" width="240" alt="Light board with a charged tile near the bottom">
  <img src="docs/images/dark.webp" width="240" alt="Dark board mid-cascade with a line blast">
</p>

## Play

Install `ryad-vX.Y.Z.apk` from **Releases**. Swipe two neighboring tiles or tap them in turn. A swap that doesn't make a match costs nothing. Swipe a special tile to trigger it without making a match.

| Match | Result |
| --- | --- |
| 3 in a row | Clear the tiles |
| 4 in a row | Charge a tile to clear a row or column |
| 5 in a row | Make a diamond that clears one color |
| L or T | Make a bomb that clears a 3×3 square |

Trigger several specials in one wave to multiply its score, up to ×4.

- **Campaign:** reach the target before you run out of moves. The game saves one campaign board after each settled move. Back returns to the menu. Replaying a completed level keeps its original target and move count.
- **Marathon:** pass score milestones to earn more moves. Each run starts fresh and leaves your campaign save alone.
- **Settings:** tap **EN / RU** to change languages. Choose a light, dark or system theme. Music, effects, vibration and reduced motion have separate controls.

## Updates and privacy

The game needs no connection to play. Release builds contact GitHub only when you tap **Updates → Check now** or opt into daily checks from the menu. No analytics, game data or identifiers are sent by the game. GitHub receives ordinary HTTPS requests, including your IP address.

If the public API is rate-limited, the game tries the release's `ryad-update.json` directly. It checks the APK's size, SHA-256, package, version and signing certificate. Downloads require your approval; Android asks again before installing. You can also install the APK from Releases yourself.

## Build and test

Use JDK 21, Android SDK Platform 36 and Build Tools 36.0.0. Set `ANDROID_HOME` or configure `sdk.dir` in an untracked `local.properties`. On Windows use `gradlew.bat` instead of `./gradlew`.

```sh
./gradlew testDebugUnitTest lintDebug assembleDebug
adb install -r app/build/outputs/apk/debug/app-debug.apk
```

Debug builds use the Android debug key. `./gradlew assembleRelease` builds a **minified, unsigned** APK. Local builds have no update channel unless you set `-Pryad.repo=OWNER/REPOSITORY`. Never use the debug key to publish a release. See [signing and tag automation](docs/releasing.md).

The optional reusable AArch64 board core lives in `app/src/main/cpp`. It
contains a small C ABI, an AArch64 triple scanner, and a JNI bridge with a
Kotlin fallback. Enable it only on a machine with the Android NDK and CMake.
In PowerShell, quote the property because the name contains a dot.

```powershell
.\gradlew.bat assembleDebug '-Pryad.native=true'
```

The isolated review snapshot and agent notes are kept in `agent-review/`.

The game uses Kotlin and the Android framework: a single `Canvas`, procedural level simulation and a small synthesizer. No runtime game engine or network SDK. [Gameplay and tuning notes (RU)](docs/game.ru.md) · [Feedback audit (RU)](docs/juice.md).

## License

The game is available under the [MIT License](LICENSE).

The bundled subsets of [Inter](app/src/main/assets/licenses/Inter-OFL.txt) and [JetBrains Mono](app/src/main/assets/licenses/JetBrainsMono-OFL.txt) are licensed under the SIL Open Font License 1.1. The source fonts are only needed to [regenerate the subsets](tools/make_fonts.py).
