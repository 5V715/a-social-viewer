# InstaView

Tiny Android app (Kotlin, no dependencies) that opens instagram.com links in a WebView,
instead of bouncing you to the Play Store or the official Instagram app.

## What it does

- Registers as a handler for `instagram.com`, `www.`/`m.instagram.com` and `instagr.am` links.
- Accepts links via the system **Share** sheet as a fallback.
- Blocks the page's "open in app" redirects (`intent://`, `instagram://`, `market://`, Play Store links)
  and drops the `; wv` WebView marker from the user agent to cut down the app-install nags.
- Strips share-tracking parameters (`igsh`, `igshid`, `utm_*`, …).
- **Embed view** (menu toggle): posts, reels and IGTV open via Instagram's public `/embed/` page,
  which shows the content without the login wall. Profiles and the feed still use the normal page.
- Login works (cookies persist), fullscreen video and photo upload are supported.
- Links to other sites open in your normal browser.

## One-time setup (Android 12+)

Only the official Instagram app can *verify* instagram.com, so Android won't route links to
InstaView automatically. Enable them once:

**App info → InstaView → Open by default → Add link → tick all instagram.com entries.**

The app offers a shortcut to that screen on first launch (and under ⋮ → *Link settings*).
If the official Instagram app is installed, it may still take precedence — uninstall or disable it.

## Build

```sh
./gradlew assembleDebug   # app/build/outputs/apk/debug/app-debug.apk
```

CI builds debug and release APKs on every push and PR (see the workflow artifacts).
Pushing a `v*` tag creates a GitHub release with the APK attached. The release APK is
signed with the debug key — fine for sideloading, not for distribution.
