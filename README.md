<h1><img src="docs/images/jukebox-icon.png" width="42" height="42" alt=""> jukebox</h1>

![The jukebox cabinet with a blue-label record on the turntable](docs/images/jukebox-cabinet.png)

jukebox is an Android app for quickly and easily switching between firmware on the **M-VAVE FM-1** over USB. It creates "records" of your most recent firmware state that are always saved before flashing another firmware. When you switch back, your previous record automatically reloads all your presets, songs, and projects from earlier.

## Get started

1. Get the APK from [Releases](../../releases).
2. On an Android 13 or newer phone with USB host and MIDI support, connect one FM-1 with a data-capable USB cable.
3. Choose or create a library folder such as `Downloads/jukebox`.
4. Create a device profile, select its flash chip generation, and tap **+ new record** to browse the catalog or import a file.

On your first switch, jukebox saves the setup already on the FM-1 as **Original setup**. When you switch records, jukebox verifies the outgoing backup before it writes, then reads the flash back to verify the new setup. A record's three-dot menu opens its backup history.

<p align="center">
  <a href="docs/images/jukebox-records.png"><img src="docs/images/jukebox-records.png" width="300" alt="jukebox on Android showing the active PERF-1 firmware and four saved records"></a>
  <br>
  <em>A device profile showing the active firmware and saved records.</em>
</p>

## Library and firmware

The library stores shared installers in `firmware/` and portable BIN and JSON backup pairs in `records/<device>/<record>/`. Use the online catalog, add FWSC installers to your local library, or import a full 1 MiB BIN from the file picker. See the [user guide](docs/usage.md) for recovery mode, firmware updates, and backup interoperability.

## Build from source

Use JDK 17, Android SDK Platform 35, and Android SDK Build Tools 35.0.0.

```sh
./gradlew :app:assembleDebug :app:testDebugUnitTest :app:lintDebug
```

For the optional firmware fixture tests, run `python3 tools/test-fixtures.py fixtures` and set `JUKEBOX_FIXTURES` to that directory. The script fetches the published fixtures and checks their SHA-256 digests.

## Credits

jukebox draws on Chris Johnson's FM-1 Backup & Restore, ekim-pl's Android FM-1 Flasher, Julius Vitkauskas's M-Flasher and m-bootloader, and The Firmware Hub's catalog. The [third-party notices](notices/) identify the upstream revisions and license texts.
