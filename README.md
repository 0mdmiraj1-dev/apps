# Samiya

Samiya is an Android 11+ gallery for original photos and videos, with a physical volume-button lock and an encrypted daily backup. Its native gallery uses a dark glass-inspired interface.

## Get started

1. Open Samiya and enter a pattern of 8–16 physical volume-button presses using both buttons. Repeat it to confirm. Samiya locks when it leaves the foreground.
2. Tap **Move photos & videos**. Choose the original files with Android's picker. Samiya verifies each original-byte copy before requesting removal. If the storage provider blocks removal, the import summary says that the source was kept. Gallery files live in Android's app-private storage.
3. Tap a photo to view it or a video to play it. The player uses Android's supported codecs and includes seeking, play/pause, and ten-second jumps. A lower-resolution preview does not change the stored file.
4. In **Settings → Set up backup**, choose or create the `Backup` folder at the top level of **Internal storage**. Set a ZIP password of at least 12 characters and keep it somewhere safe. The first backup runs immediately. Android schedules another backup on a roughly 24-hour cadence and may defer it. **Back up now** runs it on demand.

The ZIP is written to `/Backup/backup.zip`. Its media entries are encrypted with ZIP AES-256. ZIP filenames and paths are visible in archive listings. Existing entries remain in the archive and new media are compared by SHA-256 to prevent duplicates. To recover files, open the ZIP with an AES ZIP-compatible extractor and enter its password. Originals are stored beneath `media/<sha256>/`.

## Device protection

A regular installation uses Android's app-private storage and Samiya's foreground volume lock. Android's uninstall and clear-data restrictions require Samiya to be an Android device owner. Set this up only on a device you administer. Android controls eligibility and typically requires a dedicated device before accounts and managed profiles are added. For an eligible development device with ADB configured:

```sh
adb shell dpm set-device-owner com.samiya.gallery/.OwnerReceiver
```

Open **Settings → Device protection** inside Samiya to enable both policies. That Settings screen also lets the unlocked user disable the policies. Disabling them leaves Android device ownership active. The restrictions act through Android's package management and do not protect against a factory reset.

## Build

Use JDK 17 or later, Android SDK 35, and Gradle 8.9. In Android Studio, open this directory as an Android Gradle project and build the debug APK. From the command line:

```sh
./gradlew :app:assembleDebug
```

The debug APK is generated under `app/build/outputs/apk/debug/`.
