# Pinpoint for Android

Open a .pin file or its containing folder, check the preview, then rehearse or present. The bundled introduction works without a storage provider. Use a folder when a talk includes images, video or custom transitions.

Tap or click the right third of the slide to advance and the left third to go back. Tap the centre in full screen to show or hide controls. Swiping left advances and swiping right goes back. Arrow and Page Up/Down keys work with keyboards and clickers. Start system casting **after** entering full-screen presentation and stop sharing before opening notes. Mirroring shares the entire selected screen or window.

Rehearsal measures time per slide. Save a timed copy beside the original to keep media links working. Replacements are local to a deck on this device. A timed copy keeps the original paths. Refresh an offline copy after changing its media.

## Build on Linux x86_64

Use JDK 25, Android SDK 37.2 and NDK 29.0.14206865. Set ANDROID_HOME and JAVA_HOME. Install Rust 1.97 or newer with the aarch64-linux-android and x86_64-linux-android standard libraries. Gradle calls build-native.sh for both architectures.

```sh
cargo test --locked --manifest-path native/Cargo.toml --workspace --lib --release
./gradlew testDebugUnitTest lintDebug assembleDebug assembleRelease
./gradlew connectedDebugAndroidTest
```

The last command needs a dedicated test emulator. Test installation can remove existing app data. Release APKs are unsigned by default. No desktop checkout is needed.

## Compatibility

The native directory contains a source snapshot from [pinpoint-ng](https://github.com/nedrichards/pinpoint-ng/tree/42579595da629ff3bfb970be2096bbf8744a92d2), including the test fixtures and the [desktop transition planner](native/pinpoint/src/transition_renderer.rs). Android disables file probing during pathless parsing and enables slide deserialization for the transition bridge. Keep these changes when updating the snapshot. The Kotlin side owns content URIs and rendering. Embedded shell commands never execute.

The [desktop format](https://github.com/nedrichards/fun-pinpoint/blob/ef64409d225c89324f066e5ee8cb32054d4feb56/docs/presentation-format.md) is the compatibility reference. The introduction retains its [original revision](https://github.com/nedrichards/fun-pinpoint/tree/d03d45269a43715d30db187771848f795768f898). See [media credits](app/src/main/assets/introduction/ORIGIN.md) and [LGPL terms](COPYING).

Before release, check the introduction and pixel-reference.pin on a Pixel 9 and Chromebook. Compare text bounds, media, transitions and notes against both desktops. Test provider grant loss, offline reopening, camera denial, video errors, clicker input, rotation, resizing and TalkBack. Disconnect a second display while notes are visible. Test system casting separately. Verify timed copies in both desktop applications.

### Rendering and transitions

The talk target is the default duration in minutes. Slide durations are seconds, including zero. Saving a timed copy preserves the talk target.

Android uses native fonts and shaping. A trailing font size uses points at 96 dpi, and `px` sizes use stage pixels. Common Pango styles, numeric weights, span sizes, rise, foreground alpha and letter spacing are supported. Missing fonts fall back to device families. Unsupported span attributes may be ignored. Broken XML is shown literally.

After you grant access, Pinpoint checks file headers, including replacements and offline copies. Videos loop with Media3. GIFs use Android’s animated drawable decoder and share the same placement, pause controls and still previews. Codec support depends on the device. If a background is unavailable, the stage colour and caption remain visible.

Built-in effects travel by the stage width or height. Legacy JSON offsets stay in absolute stage pixels, including when mixed with a built-in effect. The desktop planner selects the layer order, easing and enabled sides for each pair of slides. Android interpolates its samples at display refresh time. A whole-slide dissolve keeps the lower page opaque so shared photographs stay at full brightness. A plain linear dissolve only needs one animated opacity.

The stage colour sits beneath the background, shading and text. Preview and presentation use the same image placement rules. A video poster covers player startup. When leaving a live camera or video slide, the app tries to capture the visible frame before releasing the view. A failed capture falls back to the video poster or stage colour.

Pinpoint keeps up to four million characters of validated custom transitions per open deck. Each transition waits up to 500 ms for the new image and any uncached external transition files. It then fixes the two page images for the duration of the effect. A late image fades in after the effect. Missing custom transitions use the desktop fade fallback. Advancing again during preparation or animation goes straight to the requested slide.

### Desktop comparisons

With fun-pinpoint built in its GNOME 51 SDK, run from the Android project root:

```sh
export PINPOINT_C_SOURCE="$(realpath ../fun-pinpoint)"
flatpak run --user --filesystem="$PWD" --filesystem="$PINPOINT_C_SOURCE:ro" \
  --env=PINPOINT_C_SOURCE="$PINPOINT_C_SOURCE" --command=sh org.gnome.Sdk//51 \
  native/pinpoint-core/build-c-oracle.sh
cargo build --locked --manifest-path native/Cargo.toml -p pinpoint-core --bins
native/target/debug/pinpoint-compare-oracles native/pinpoint-core/pinpoint-c-oracle \
  native/tests/fixtures/*.pin native/tests/fixtures/folder-access/demo.pin \
  app/src/main/assets/introduction/introduction.pin
```

The C adapter emits lowercase diagnostic severities to match the Rust JSON representation. This comparison checks model data, source analysis and legacy transition samples. It does not test Android font metrics or hardware codecs.

The launcher vector adapts the fun-pinpoint desktop icon. The test clips are documented in [media fixture provenance](native/tests/fixtures/media-formats/README.md).

## Updating the core

Run `./vendor-core.sh check` offline or `./vendor-core.sh compare` with a sibling pinpoint-ng checkout. To refresh from a clean Android worktree, run `./vendor-core.sh update REV` and review the diff, workspace dependencies, lockfile and test results. Set PINPOINT_NG to an absolute path for another checkout. The import uses the recorded Git revision and applies [the Android changes](native/android.patch) before replacing the snapshot.

## Local signing

Both builds use com.nedrichards.pinpoint. In ignored local.properties set `androidDebugSigning.storeFile` to an existing debug keystore. The standard Android debug credentials apply unless overridden with the same prefix and storePassword, keyAlias or keyPassword. Set `pinpoint.debugSignRelease=true` for personal release builds signed with that key.

Production signing takes priority. Supply storeFile, storePassword, keyAlias and keyPassword in ignored keystore.properties, or use pinpoint-prefixed Gradle or local properties. Environment fallbacks are PINPOINT_KEYSTORE_FILE, PINPOINT_KEYSTORE_PASSWORD, PINPOINT_KEY_ALIAS and PINPOINT_KEY_PASSWORD. Partial configuration fails the build.

## Releases and updates

The [GitHub releases](https://github.com/nedrichards/pinpoint-android/releases) contain the initial personal-testing APK and its SHA-256 checksum. The initial APK is signed with the maintainer's local Android debug key. Updates must use the same signing certificate and a higher `versionCode`. Keep that key backed up securely.

For a production build, configure all four signing properties described above. An explicitly configured production key takes priority over the personal debug signing option. Never commit keystores or passwords. See [CHANGELOG.md](CHANGELOG.md) for release notes.
