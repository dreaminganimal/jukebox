<h1><img src="docs/images/jukebox-icon.png" width="42" height="42" alt=""> jukebox</h1>

![A blue-label record spinning in the jukebox cabinet](docs/images/jukebox-cabinet.gif)

jukebox is an Android app for quickly and easily switching between firmware on the **M-VAVE FM-1** over USB. It creates "records" of your most recent firmware state that are always saved before flashing another firmware. When you switch back, your previous record automatically reloads all your presets, songs, and projects from earlier.

## Safety First

- **Double-Check Everything.** Every step of the firmware process is verified twice.
- **Protect Against Bricking.** jukebox optionally installs m-bootloader, providing effortless recovery.
- **Own Your Backups.** Easily access, copy, and restore your backups on your own terms.
- **Preserve Your Changes.** Every record retains its complete backup history.

## Record Keeping

- **What’s in a record?** A record keeps the backup history for one firmware setup, including its presets, songs, and projects. You can keep separate records for different setups that use the same firmware.
- **How do I create a record?** Tap "+ new record" to choose firmware from the catalog or import an installer or a full FM-1 backup.
- **How do I back up or restore a record?** Tap the record marked "on device" to back it up without switching. To restore, tap another record for its latest backup or open its three-dot menu to choose an earlier one.
- **How do I copy a device profile?** In **device profiles**, tap **⋯ → duplicate** to copy its records, artwork, and backup history.
- **Where are my files?** Navigate to your library folder (default `Downloads/jukebox`). `records/` holds your device profiles and backups. `firmware/` holds installers you’ve downloaded or added yourself. Copy the whole library folder to take it with you.

<!-- An unmatched fragment keeps GitHub from opening these screenshots at full size. -->
<p align="center">
  <a href="#jukebox-screenshot-preview"><img src="docs/images/jukebox-records.png" width="220" alt="Records screen showing the active PERF-1 firmware and four saved records"></a>
  <a href="#jukebox-screenshot-preview"><img src="docs/images/jukebox-firmware-library.png" width="220" alt="Firmware library with search, filters, offline installers, and a favorite"></a>
  <a href="#jukebox-screenshot-preview"><img src="docs/images/jukebox-switching-records.png" width="220" alt="Switching records checklist showing the saved backup and live flashing progress"></a>
</p>

## Get Started

1. Get the APK from [Releases](../../releases).
2. On an Android 13 or newer phone with USB host and MIDI support, connect one FM-1 with a data-capable USB cable.
3. On first launch, approve access to `Downloads/jukebox` in Android’s folder picker.
4. In **device profiles**, select your profile or tap **+ new profile** and choose its flash chip generation. Then tap "+ new record" to browse the catalog or import a file.

On your first switch, jukebox saves the existing setup under the detected firmware name when available.

See the [jukebox manual](docs/manual.md) for device profiles, backups, firmware browsing, and troubleshooting.

## Build from Source

Use JDK 17, Android SDK Platform 35, and Android SDK Build Tools 35.0.0.

```sh
./gradlew :app:assembleDebug :app:testDebugUnitTest :app:lintDebug
```

For the optional firmware fixture tests, run `python3 tools/test-fixtures.py fixtures` and set `JUKEBOX_FIXTURES` to that directory. The script fetches the published fixtures and checks their SHA-256 digests.

## Credits

jukebox draws on Chris Johnson's FM-1 Backup & Restore, ekim-pl's Android FM-1 Flasher, Julius Vitkauskas's M-Flasher and m-bootloader, and The Firmware Hub's catalog. The [third-party notices](notices/) identify the upstream revisions and license texts.
