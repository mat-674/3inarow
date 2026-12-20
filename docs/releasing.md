# Publishing Android releases / Публикация релизов

The workflow needs a **public** GitHub repository. The APK embeds `GITHUB_REPOSITORY` at build time, not a token. Forks publish to their own channel. The game does not support private releases.

## 1. Set up signing once / Один раз настройте подпись

Если игру уже распространяли, используйте **тот же приватный ключ**, что и у предыдущего релиза. Старые локальные APK этого проекта подписывались отладочным ключом. Android не установит сборку с новой подписью поверх старой. Удаление приложения может стереть прогресс. Не публикуйте debug-ключ и не используйте его для новых релизов.

For a **new** channel, generate a dedicated key **outside the checkout**. Use JDK 21's `keytool` and a long random password. Keep a secure offline backup of the keystore and password: losing the key breaks in-place updates. The certificate subject is public; avoid personal details.

```sh
keytool -genkeypair -storetype PKCS12 -keystore ryad-release.p12 -alias ryad -keyalg RSA -keysize 3072 -validity 10000 -dname "CN=Ryad Release"
```

In **Settings → Secrets and variables → Actions → New repository secret** add:

| Secret | Value |
| --- | --- |
| `ANDROID_KEYSTORE_BASE64` | Base64 of the entire `.p12` file, not its path |
| `ANDROID_KEYSTORE_PASSWORD` | Keystore password |
| `ANDROID_KEY_ALIAS` | `ryad` for the command above |
| `ANDROID_KEY_PASSWORD` | Key password; same as the store password for this PKCS12 file |

PowerShell: copy the encoded file to the clipboard without printing it. Clear the clipboard after pasting. Base64 **is not encryption**.

```powershell
[Convert]::ToBase64String([IO.File]::ReadAllBytes((Resolve-Path .\ryad-release.p12).Path)) | Set-Clipboard
```

Alternatively, with `gh` authenticated, use `base64 -w0 ryad-release.p12 | gh secret set ANDROID_KEYSTORE_BASE64 --repo OWNER/REPO` on Linux. Enter the other values through the web UI or `gh secret set NAME --repo OWNER/REPO` interactively. **Never** commit these values or put passwords in command arguments. Protect `main` and restrict creation of `v*` tags to trusted maintainers. A release tag runs code from that commit with access to signing secrets.

## 2. Publish / Опубликуйте тег

Сначала отправьте `main` и дождитесь зелёного **Android CI**. Затем поставьте новый тег на проверенный коммит:

```sh
git tag -a v1.0.0 -m "Ryad 1.0.0"
git push origin v1.0.0
```

Use strictly increasing `vMAJOR.MINOR.PATCH` tags, no leading zeros, pre-release or build suffixes. `versionName` is the tag without `v`. `versionCode = major × 1,000,000 + minor × 1,000 + patch`, with major 0–2099, minor/patch 0–999 and code > 0. No manual version bump is required.

[Android release](../.github/workflows/release.yml) runs tests and lint, builds with R8, signs with `apksigner`, verifies signature and alignment, then publishes three files together with generated release notes:

- `ryad-v1.0.0.apk` — install this file;
- `ryad-v1.0.0.apk.sha256` — run `sha256sum -c ryad-v1.0.0.apk.sha256` in the same directory;
- `ryad-update.json` — the fallback for `GET /repos/OWNER/REPO/releases/latest` errors, including 403 and 429.

GitHub's automatic release notes and asset uploads use the workflow token with `contents: write`. No personal token is needed. A missing key fails the job; it never falls back to debug signing. Don't replace APKs on existing tags. If a failed upload left a draft, inspect it and remove the incomplete draft before re-running the job.

## 3. Smoke test / Проверка

1. Install the first signed release. Confirm **Updates → Check now** reports no update. In the menu switch English/Russian; check a campaign save survives Back and restart.
2. Publish the next patch. On the old build, check for updates, download and confirm the Android installer. On first use, allow installation from this source in Android settings. Confirm the new version and save, then revoke the permission if desired.
3. Check `https://github.com/OWNER/REPO/releases/latest/download/ryad-update.json` in a browser. The URL, size and digest should match the signed APK. A successful but invalid API response is rejected, not retried. The fallback handles an exhausted API quota, **not** a block of GitHub or its asset CDN.

For a local rehearsal: `./gradlew testDebugUnitTest lintDebug assembleRelease -Pryad.version=1.0.0 -Pryad.repo=OWNER/REPO`. The output is `app/build/outputs/apk/release/app-release-unsigned.apk`; sign it before installing. `tools/release.py` reads Gradle output metadata plus the signed APK in the working directory and expects `GITHUB_REF_NAME` and `GITHUB_REPOSITORY`.
