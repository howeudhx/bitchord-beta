# Deploy and release

## Beta APK (the only channel this app ships on)

Environment for every Gradle run — without it the Android plugin picks up a
read-only `$HOME/.android` and fails to apply the plugin:

```sh
export HOME=/vercel/sandbox/home \
       ANDROID_HOME=/vercel/sandbox/android-sdk \
       ANDROID_SDK_ROOT=/vercel/sandbox/android-sdk \
       ANDROID_USER_HOME=/vercel/sandbox/home/.android \
       JAVA_HOME=/opt/java/jdk
```

Use `--offline --no-daemon`: the caches are warm, and a reused daemon keeps the
`HOME` it started with.

```sh
./gradlew --offline --no-daemon :app:assembleDevRelease
```

Output: `app/build/outputs/apk/dev/release/app-dev-arm64-v8a-release.apk`
(~48 MB, `com.dev.bitchord`, arm64 only).

Version: bump `bitchordVersionCode` and `bitchordBetaSuffix` in the root
`build.gradle.kts`. Verify what was built:

```sh
/vercel/sandbox/android-sdk/build-tools/36.0.0/aapt2 dump badging <apk> | head -1
```

## Publishing

1. `git push origin main`, with the token through a credential helper
   (`$GITHUB_TOKEN`), never in the URL or a file.
2. `POST /repos/howeudhx/bitchord-beta/releases` with
   `tag_name: v1.10.1-betaN`, `target_commitish: "main"`, `prerelease: true`.
   A commit SHA is rejected ("tag_name is not a valid tag"); `main` works.
3. `POST` the APK to the returned `upload_url` as
   `BitChord-Beta-<version>-arm64-v8a.apk` (content type
   `application/vnd.android.package-archive`).
4. Replace an asset: `DELETE /releases/assets/{id}`, upload again same name.
5. `PATCH /git/refs/tags/<tag>` with the final SHA and `force: true` so the tag
   matches the uploaded APK.
6. Check the published file: `HEAD` the `browser_download_url`, expect `200`
   and the exact byte size; quote the local `md5sum` in the reply.

## Tests

```sh
./gradlew --offline --no-daemon :app:testDevDebugUnitTest --tests 'com.music.bitchord.Certificate*'
```

The whole suite: `./gradlew --offline --no-daemon :app:testDevDebugUnitTest`.
Read the real total off `app/build/test-results/testDevDebugUnitTest/*.xml`
(192 classes, 1656 tests, 1 skipped as of 1.5.4 with the vault and mesh work);
Gradle's console will not give you a count. `LocaleStringsTest` used to fail for
all 17 non-English locales — every locale values file now carries the
certificate, font, terms and low-performance strings, so a new key must be
added to all 19 of them, not just `values/` and `values-th/`.
