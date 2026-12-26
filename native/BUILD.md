# Building the patched native library

This guide follows the [Windows x86_64 build](../.github/workflows/build.yml) from the upstream
sources to a tested DLL inside the Sable Monitor JAR. CI also publishes the DLL separately on
release tags. See [README.md](README.md) for the profiling model and version pins.

## 1. Prerequisites

Use **Git Bash on Windows** and run the Bash blocks in order in the same shell, starting at the
Sable Monitor repository root. Check that each command succeeds before continuing.

| Tool | Purpose |
|---|---|
| Git | Clone both sources and apply the patches with LF line endings |
| Rustup with the x86_64 MSVC host | Install the nightly toolchain pinned by Sable for `simd-nightly` |
| Visual Studio Build Tools | Install the Desktop development with C++ workload and Windows SDK |
| Python 3 | Download and verify the dependencies in the patched `Cargo.lock` |
| JDK 21 (x86_64) | Run the standalone JNI tests, build the mod with the Gradle wrapper and inspect the JAR |

The initial downloads require network access. The Cargo build and Rust test below run offline
once the toolchain and vendored crates are in place.

## 2. Check out the sources

Start with fresh checkouts. The patches expect Sable and Rapier to be siblings under
`.native-src/`. The Git settings below apply only to these clones.

```bash
WS="$PWD"
SABLE_TAG=mc1.21.1-2.0.6-neoforge
RAPIER_REV=38e92f117590862481a53df6fc69a5d893e29186
SABLE="$WS/.native-src/sable"
RAPIER="$WS/.native-src/rapier"
SABLE_RUST_DIR="$SABLE/sable_rapier/src/main/rust"

rustup toolchain install nightly-2026-01-29 --profile minimal
git clone --config core.autocrlf=false --config core.eol=lf \
  --branch "$SABLE_TAG" --depth 1 https://github.com/ryanhcode/sable "$SABLE"
git clone --config core.autocrlf=false --config core.eol=lf \
  https://github.com/ryanhcode/rapier "$RAPIER"
git -C "$RAPIER" checkout "$RAPIER_REV"
```

## 3. Apply the patches

Apply both patches from the same Sable Monitor revision, once per clean checkout.

```bash
git -C "$RAPIER" apply "$WS/native/patches/rapier-profiling.patch"
git -C "$SABLE" apply "$WS/native/patches/sable-rapier-profiling.patch"
```

The [Rapier patch](rapier/PATCH.md) adds the profiling module and instruments contacts and
island solves. [profiling.rs](rapier/src/profiling.rs) is a reference copy. The
[Sable patch](sable_rapier/PATCH.md) calls `rapier3d::profiling::take_slot`, updates the lockfile
and points `$SABLE_RUST_DIR/rapier/Cargo.toml` at `../../../../../../rapier/crates/rapier3d`.
With the layout above, no manual edits are needed.

## 4. Vendor the dependencies

The patched `$SABLE_RUST_DIR/.cargo/config.toml` redirects crates.io to `vendor/` in that
workspace. CI uses the [vendoring script](tools/vendor.py) with Python 3. Replace `py -3` with
`python3` if needed.

```bash
py -3 "$WS/native/tools/vendor.py" \
  "$SABLE_RUST_DIR/Cargo.lock" "$SABLE_RUST_DIR/vendor" 8
```

The script verifies each download against its lockfile checksum and writes Cargo's
`.cargo-checksum.json` files. Wait for `done, 0 failure(s)`. You can rerun the command to
retry failed downloads.

If you prefer Cargo's built-in downloader, run `cargo vendor --locked vendor` from
`$SABLE_RUST_DIR` in place of the Python command. The patch already supplies the source
configuration that Cargo prints.

## 5. Build and test the native library

Run Cargo from the Sable Rust workspace so it finds the pinned toolchain and vendor configuration.

```bash
cd "$SABLE_RUST_DIR"
cargo build --release --locked --offline --lib
cargo test --release --locked --offline --lib -p sable_rapier
```

The Rust test is an additional local check. Look for
`scene::profile_state_tests::drains_once_after_stopping_per_scene ... ok`. It checks that
each scene drains pending samples once after profiling stops and skips subsequent disabled ticks.
The [Rapier module tests](rapier/PATCH.md#tests) run separately in the Rapier workspace.

Set the library path and the resource name for Windows x86_64.

```bash
LIB="$SABLE_RUST_DIR/target/release/sable_rapier.dll"
NATIVE_NAME=sable_rapier_x86_64_windows.dll
```

For a local build on another platform, use a matching native toolchain and JDK. Adjust `LIB`
and `NATIVE_NAME` according to `PatchedNatives.fileName()`. CI currently tests only Windows x86_64.

| Example target | File in `target/release/` | Resource name |
|---|---|---|
| Windows x86_64 | `sable_rapier.dll` | `sable_rapier_x86_64_windows.dll` |
| Linux x86_64 | `libsable_rapier.so` | `sable_rapier_x86_64_linux.so` |
| macOS aarch64 | `libsable_rapier.dylib` | `sable_rapier_aarch64_macos.dylib` |

### Run the standalone JNI tests

CI runs [these tests](tests/NativePhysicsProfile.java) directly against the new library before
copying it into resources. The test classes use the same Java package and class names as the
native bindings. Keep them on their own classpath. They run without Minecraft or Gradle.

```bash
cd "$WS"
javac -d build/native-tests native/tests/*.java
java -cp build/native-tests dev.wphuujmhu.sablemonitor.natives.NativePhysicsProfile "$LIB"
```

Expect `Profiling JNI tests passed`. The tests check that

- slot reuse leaves a published snapshot unchanged
- pending samples stay with their scene and are discarded on removal even while sampling is off
- all 32 bodies in one island receive solver credit over two substeps
- stopping before the first tick preserves the pending snapshot and sampling can resume

## 6. Package and verify the mod

Copy the tested library into the mod's resources before running Gradle. These resources are
git-ignored. Gradle can still produce a JAR if the DLL is missing, so verify the packaged file.

```bash
cd "$WS"
ENTRY="natives/sable_rapier/$NATIVE_NAME"
mkdir -p src/main/resources/natives/sable_rapier
cp "$LIB" "src/main/resources/$ENTRY"
bash ./gradlew build
```

Compare the JAR entry with the exact library that passed the JNI tests. This extracts only the
selected entry into a temporary directory under `build/`.

```bash
VERSION=$(sed -n 's/^mod_version=//p' gradle.properties | tr -d '\r')
JAR="$WS/build/libs/sablemonitor-$VERSION.jar"
VERIFY=$(mktemp -d "$WS/build/verify-native.XXXXXX")
(cd "$VERIFY" && jar --extract --file "$JAR" "$ENTRY") &&
  cmp "$LIB" "$VERIFY/$ENTRY" && echo "Verified $ENTRY in $JAR"
```

A successful comparison prints `Verified natives/sable_rapier/...`. Separate builds of the same
sources can differ at the byte level, for example because of MSVC linker timestamps. Use the
release DLL when checking the contents of a release JAR.

## 7. Check it in game

Launch Minecraft 1.21.1 with NeoForge, Sable 2.0.6 and the new mod JAR. Look for
`loaded patched rapier natives from` in the log. The loader extracts the library under
`.sable/natives/` with a content hash in the filename.

Run `/sablemonitor profile start` in a dimension with an active sub-level. Wait a few physics
ticks, run `/sablemonitor dump` and finish with `/sablemonitor profile stop`.

For a headless check, add both options to the **Minecraft server JVM**.

```text
-Dsablemonitor.profile=true
-Dsablemonitor.profile.log=true
```

The server logs the overworld profile every 20 ticks when snapshots are available. Look for
lines like this one.

```text
probe t=1180 step=0.074ms/tick substeps=2 broad=0.003 collision=0.007 islands=0.000 physics=0.059
```

## Troubleshooting

| Symptom | What to check |
|---|---|
| `patch does not apply` | Check the pinned revisions, LF line endings and whether the patches have already been applied. |
| `SEC_E_NO_CREDENTIALS` or certificate errors | Check the proxy and trusted certificates. The Python script uses a separate TLS stack from Cargo on Windows. |
| `no matching package named ...` while offline | Rerun [step 4](#4-vendor-the-dependencies) with the patched lockfile and check for download failures. |
| `cannot find function take_slot` | Check that the Sable manifest resolves to the sibling Rapier checkout with the matching patch applied. |
| `UnsatisfiedLinkError` | Check the JDK architecture, library path and JNI exports below. |
| `AccessDeniedException` on Windows | Close any stale game process still holding the DLL and retry. |
| The loader falls back to Sable's stock library | Verify the JAR entry for the current platform and check the startup log for extraction or loading errors. |
| Global stage timings stay at zero under load | Check that the local `rapier3d` dependency enables `profiler` alongside `simd-nightly` and `parallel`. |
| The physics step has a duration but the table is empty | Check for an active sub-level in the sampled dimension. A tick can have global timings without any tagged contacts or solver work. |

To inspect exports on Windows, run this from the Sable Rust workspace in a Visual Studio
Developer PowerShell session.

```powershell
dumpbin /exports target\release\sable_rapier.dll | Select-String "Java_"
```

The library must retain Sable's JNI bindings, including `Rapier3D_step`, and add both profiling
exports.

```text
Java_dev_ryanhcode_sable_physics_impl_rapier_Rapier3D_step
Java_dev_wphuujmhu_sablemonitor_natives_NativePhysicsProfile_setEnabled0
Java_dev_wphuujmhu_sablemonitor_natives_NativePhysicsProfile_takeProfile0
```
