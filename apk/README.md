# Android app

A native Android shell around the web app in this repo. It opens the deployed
site (`https://ijishnupr.github.io/exp-tracker/`) in a WebView, so **every web
deploy reaches the app on its next launch**. A new APK is only needed when
something in `apk/` changes.

What the native side adds:

| Feature | How |
|---|---|
| **Bank SMS → entries** | Incoming debit/credit SMS are queued and added as entries when the app is open (Settings › Bank SMS). The inbox can also be scanned for the last 7/30/90 days, with a review step. |
| Google sign-in | Google blocks its sign-in page inside WebViews, so the app uses Android's account picker (Credential Manager) and passes the token to Firebase. |
| Excel export | Saved with Android's "Save to" picker. |
| CSV import | Android's file picker. |
| Splash, status bar | System splash held until the page paints; bars follow the in-app theme. |

The SMS parsing itself is in `src/lib/smsParse.js`, on the web side, so it can
be improved with a normal web deploy. The app only keeps OTPs and personal
messages out of the queue (`SmsStore.kt`).

## One-time setup

### 1. Register the app with Firebase (for Google sign-in)

Firebase console › Project settings › General › **Add app › Android**:

- Package name: `io.github.ijishnupr.exptracker`
- Debug signing certificate SHA-1: the SHA-1 of `apk/release.jks`:

  ```bash
  keytool -list -v -keystore apk/release.jks -alias exptracker | grep SHA1
  ```

You can skip downloading `google-services.json`; the app does not use it.
Registering the SHA-1 is what lets Google sign-in work in this APK.

Then copy the **Web client ID**: Authentication › Sign-in method › Google ›
Web SDK configuration (it ends in `.apps.googleusercontent.com`).

### 2. Give GitHub Actions what it needs

Repository › Settings › Secrets and variables › Actions:

| Kind | Name | Value |
|---|---|---|
| Variable | `GOOGLE_WEB_CLIENT_ID` | the Web client ID from step 1 |
| Secret | `ANDROID_KEYSTORE_BASE64` | `base64 -w0 apk/release.jks` |
| Secret | `ANDROID_KEYSTORE_PASSWORD` | `KEYSTORE_PASSWORD` from `apk/keystore.properties` |

Or from a terminal:

```bash
gh variable set GOOGLE_WEB_CLIENT_ID --body "1234-abc.apps.googleusercontent.com"
base64 -w0 apk/release.jks | gh secret set ANDROID_KEYSTORE_BASE64
grep KEYSTORE_PASSWORD apk/keystore.properties | cut -d= -f2 | gh secret set ANDROID_KEYSTORE_PASSWORD
```

**Back up `apk/release.jks` and `apk/keystore.properties`** (a password
manager is fine). They are gitignored on purpose. If they are lost, a new APK
cannot install over the old one: you would have to uninstall, and register the
new SHA-1 with Firebase.

## Building

Pushing a change under `apk/` to `main`, or running **Build Android APK** from
the Actions tab, builds a signed APK. It is attached to a new GitHub release
(`android-<n>`), which you can open on the phone to install. The first install
asks you to allow installs from your browser or the GitHub app.

To build locally, open `apk/` in Android Studio, or run
`gradle assembleRelease` from `apk/` with the Android SDK installed. The signing
values are read from `apk/keystore.properties`; `GOOGLE_WEB_CLIENT_ID` can go
there too.

Settings (environment variable, `-P` property, or `keystore.properties`):

| Name | Default | |
|---|---|---|
| `APP_URL` | `https://ijishnupr.github.io/exp-tracker/` | site the app opens |
| `GOOGLE_WEB_CLIENT_ID` | none | needed for sign-in |
| `VERSION_CODE` / `VERSION_NAME` | `1` / `1.0.0` | CI uses the run number |
| `KEYSTORE_FILE`, `KEYSTORE_PASSWORD`, `KEY_ALIAS`, `KEY_PASSWORD` | none | release signing |

## Notes

- **Play Store:** Google only allows `READ_SMS`/`RECEIVE_SMS` for apps whose core
  purpose is SMS, so this APK is for installing directly, not for the Play Store.
- SMS are added when the app is open (or the next time it is opened). If one
  arrives while the app is closed, a notification says so.
- The first launch needs a connection. After that the site's service worker
  and the Firestore cache make it work offline, as the PWA does.
