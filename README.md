# Live Safar for Android

Live Safar is a Kotlin and XML Android app for Android 7.0 and later. The first distribution target is a directly installed APK. The debug build uses `com.livesafar.passenger.preview`; the proposed release package is `com.livesafar.passenger`.

## Build and install the preview

Open this folder in Android Studio, select a Gradle JDK between 17 and 25, and install Android SDK Platform 36. From PowerShell in the project folder, run:

```powershell
.\gradlew.bat :app:assembleDebug :app:testDebugUnitTest :app:lintDebug
adb install -r .\app\build\outputs\apk\debug\app-debug.apk
```

You can also copy the APK to your phone and open it there. Android may prompt you to allow APK installation for the app you used to open the file. The preview starts without external configuration and displays the transit-feed status until Firebase is connected.

## Connect Firebase

1. Create a Firebase project and a **Realtime Database** instance in locked mode.
2. In **Realtime Database → Rules**, paste and publish [firebase/database.rules.json](firebase/database.rules.json). The rules allow guest reads of public transit data, protect private driver assignments, and limit bus position writes to the authenticated driver assigned to that bus.
3. Import or enter the real transit catalog under `catalog`. Sign-in and driver assignments belong in Firebase Authentication and the private `drivers` node. Keep passenger names, personal driver identifiers and other private data out of the public nodes.
4. Enable **Email/Password** in Firebase Authentication. Create each driver account in the console and set `drivers/<auth-uid>/busId` to the key of its bus in `catalog/buses`. Share each account's credentials with its driver privately.
5. Set `FIREBASE_DATABASE_URL` to the Realtime Database instance URL and `FIREBASE_WEB_API_KEY` to the Firebase project's Web API Key. Put these values in your user-level Gradle properties file or set these environment variables before building. The Web API key is Android client configuration. Keep service-account keys and database secrets out of the Android app.
6. Enable **Maps SDK for Android** in Google Cloud. Restrict its API key to the SDK and the matching Android package and signing SHA-1. Use `./gradlew :app:signingReport` to find the fingerprint. Set `MAPS_API_KEY` in your user-level Gradle properties or environment and rebuild. The debug package is `com.livesafar.passenger.preview`. The release package is `com.livesafar.passenger` and uses the release certificate. See [Google Maps Android setup](https://developers.google.com/maps/documentation/android-sdk/get-api-key).
7. Build and install the configured APK on two phones. On the driver's phone, open **Profile → Driver mode**, sign in, grant precise location, and keep the sharing screen open. On the passenger phone, open **Live Map** and verify that the assigned bus appears and updates. Stop sharing and verify that the position becomes stale after two minutes.

See [Firebase REST authentication](https://firebase.google.com/docs/database/rest/auth) and [Firebase security rules](https://firebase.google.com/docs/database/security).

## Realtime Database contract

| Path | Fields |
| --- | --- |
| `catalog/stops/<stop-id>` | `name`, optional `city`, optional numeric `latitude` and `longitude` |
| `catalog/routes/<route-id>` | `name`, optional `operator`, ordered `stopIds` array, optional `geometry` array of `latitude` and `longitude` objects |
| `catalog/buses/<bus-id>` | `number`, `routeId`, optional `operator` and `status` |
| `catalog/announcements/<announcement-id>` | `message`. Remove expired messages in Firebase. |
| `drivers/<auth-uid>` | `busId` |
| `locations/<bus-id>` | Android writes numeric `latitude`, `longitude`, `capturedAt` in Unix milliseconds, and optional `heading` in degrees. |

Use a separate route record for each direction. Store `stopIds` in travel order, with the destination at the end. The catalog and bus locations are joined by bus and route IDs. The passenger app polls locations while it is visible and retains the last in-memory data if a refresh fails. Favorites and recent searches persist locally. Driver GPS sharing stops when the sharing dialog closes or the activity goes to the background.

## Build a signed APK for distribution

After the two-phone test passes, use **Build → Generate Signed Bundle / APK → APK** in Android Studio. Choose **release** and sign with a keystore you control. Back up that keystore securely so future APKs can update existing installs. Distribute the signed file from `app/build/outputs/apk/release/`. The debug preview and the release build install side by side.

Push notifications, passenger accounts, and hosted support or legal pages need separate configuration or content.
