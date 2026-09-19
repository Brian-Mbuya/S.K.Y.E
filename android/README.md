# android/

The Jarvis Android app — Kotlin + Jetpack Compose, offline-first (Room as the
source of truth).

## Status

The app is compiler-verified and currently includes:

- Gradle (Kotlin DSL + version catalog), Compose (Material 3), single activity.
- **Room** (one `outbox_events` entity) — proves the KSP/annotation plumbing.
- **Retrofit + kotlinx.serialization + OkHttp**, runtime-configurable base URL.
- **DataStore** settings (base URL + JWT).
- Chat and Settings screens connected to the private Tailscale backend.
- A signed, self-hosted update checker and installer.

FCM remains deliberately disabled until the Firebase Android configuration and
server service-account file exist. The backend ingestion-completion trigger is
already wired without sending filenames or document identifiers through FCM.

## Wireless updates (no USB debugging)

The first release-signed APK is installed from the Dell over Tailscale. After
that, the app checks `/app/update/check` at launch and offers **Update Jarvis**
when a newer signed build is ready.

On Android changes pushed to `main`, GitHub Actions builds an unsigned private
release. The Dell's scheduled task pulls it outbound, verifies it, signs it with
the local-only Jarvis key, and places it in `docker/updates/`. GitHub never gets
the signing key or SSH/Tailscale access to the Dell.

**The Dell can also build it itself** (since 2026-09-20 — JDK 17 and the SDK
are in `C:/JarvisAI/android`, no GitHub in the loop):

```bash
bash scripts/stage-android-release.sh
```

builds the release from the working tree, signs it with `.signing/` (created
on first run; back that folder up — losing it means a reinstall) and stages
`docker/updates/`. A key change means one manual install from
`https://<dell>.<tailnet>.ts.net/app/update/latest.apk`; every build after
that arrives over the air. Debug builds and the JVM tests:

```bash
cd android && JAVA_HOME=C:/JarvisAI/android/jdk ANDROID_HOME=C:/JarvisAI/android/sdk ./gradlew --no-daemon assembleDebug testDebugUnitTest
```

## Open & run

1. Open **Android Studio** → *Open* → select this `android/` folder.
2. Let it **Gradle sync**. If prompted, allow it to download Gradle 8.9 and set
   up the wrapper. It will also create `local.properties` (your SDK path).
3. Start an emulator or install the release APK from the private Tailscale URL.
4. **Run** ▶. The app opens on the connection screen.
5. Make sure the backend is up (`docker compose … up -d`), then tap
   **Check connection**:
   - Emulator: base URL `http://10.0.2.2:8000` (the default) reaches your PC's
     `localhost:8000`.
   - Real phone: use the Dell's Tailscale/LAN IP, e.g. `http://100.x.y.z:8000`.

A green `OK — ok, v0.1.0` means the app talks to the backend.

## If the build complains

Paste the Gradle/compile error back and I'll fix it. The most likely culprits
are version-catalog mismatches (AGP / Kotlin / KSP / Compose BOM) — Android
Studio's suggested fixes are usually right.
