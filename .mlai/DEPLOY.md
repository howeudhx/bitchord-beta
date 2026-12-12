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

Use `--offline --no-daemon` for a release build once the caches are warm (a
reused daemon keeps the `HOME` it started with). A cold cache is not warm:
`--offline` then fails on whatever was never downloaded, and unit-test
dependencies are usually the first thing missing.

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

## A fresh sandbox needs three fixes before Gradle runs

1. The wrapper distribution may exist only as a `.part` under
   `~/.gradle/wrapper/dists/gradle-8.11.1-bin/<hash>/`, and Java cannot fetch
   it (`UnknownHostException: services.gradle.org`). `curl` can: download the
   zip, unzip it into that `<hash>` directory and `touch
   gradle-8.11.1-bin.zip.ok`.
2. Java ignores the environment proxy variables. Pass the egress proxy to
   Gradle as JVM system properties, read from `$https_proxy` without printing
   it: `GRADLE_OPTS="-Dhttps.proxyHost=$host -Dhttps.proxyPort=$port
   -Dhttp.proxyHost=$host -Dhttp.proxyPort=$port"`. Without it every artifact
   resolution fails, starting with `kotlin-stdlib`.
3. `gradlew` has no exec bit in the checkout: run `bash gradlew` or `chmod +x`.

Platform 36 installs itself from dl.google.com on the first configure (again
only with the proxy properties set); `compileSdk = 37` is accepted by AGP
8.10.1 because `android.properties` carries `android.suppressUnsupportedCompileSdk=36,37`.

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
bash gradlew --no-daemon :app:testDevDebugUnitTest --tests 'com.music.bitchord.Certificate*'
```

The whole suite: `bash gradlew --no-daemon :app:testDevDebugUnitTest`.
Read the real total off `app/build/test-results/testDevDebugUnitTest/*.xml`
(194 classes, 1673 tests, 1 skipped on 2026-12-12, with the update-gate and 3D
work); Gradle's console will not give you a count. `LocaleStringsTest` used to
fail for all 17 non-English locales — every locale values file now carries the
certificate, font, terms and low-performance strings, so a new key must be
added to all 19 of them, not just `values/` and `values-th/`.

## Secrets the build reads from the machine, never from the repo

`LASTFM_API_KEY`, `LASTFM_SECRET` and `PO_TOKEN_API_KEY` come from
`local.properties` or the environment and land in `BuildConfig`. Empty is a
supported state: poToken minting then reports "PO_TOKEN_API_KEY is not
configured" and playback falls back instead of calling Google with an empty
`x-goog-api-key`. A machine without `local.properties` therefore builds an APK
with no poToken key.
