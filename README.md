# InstaView

Tiny Android app (Kotlin, no dependencies) that opens social media links in a WebView,
instead of bouncing you to the Play Store or the official app.

## Supported sites

| Site      | Hosts                                                         | Embed view (single post, no login wall) |
|-----------|---------------------------------------------------------------|-----------------------------------------|
| Instagram | instagram.com, www./m., instagr.am                            | posts, reels, IGTV                      |
| TikTok    | tiktok.com, www./m., vm./vt. short links                      | videos, photo posts                     |
| X         | x.com, twitter.com (+ www./mobile.)                           | posts (via platform.twitter.com)        |
| Threads   | threads.net, threads.com (+ www.)                             | posts                                   |
| Reddit    | reddit.com, www./m./old./new., redd.it                        | –                                       |
| Facebook  | facebook.com, www./m./web., fb.com, fb.watch                  | –                                       |
| Pinterest | pinterest.com, www./de., pin.it                               | –                                       |

Adding a site = one entry in `Sites.ALL` plus its hosts in the manifest (a unit test keeps them in sync).

## What it does

- Registers as a handler for the hosts above, and accepts links via the system **Share** sheet.
- Blocks "open in app" redirects (`intent://`, `instagram://`, `snssdk…://`, `market://`, Play Store,
  onelink/app.link) and drops the `; wv` WebView marker from the user agent to cut down install nags.
- Strips share-tracking parameters (`igsh`, `_t`/`_r`, `s`/`t`, `share_id`, `utm_*`, `fbclid`, …).
- **Hides overlays** (on by default, ⋮ → *Hide overlays & app nags*): app banners, "open in app",
  login / sign-up / cookie / promo pop-ups and their dimmed backdrops are hidden, scrolling is
  unlocked and blur removed. Anything containing a video or lots of text is never touched.
  Logic: [`cleanup.js`](app/src/main/assets/cleanup.js), tested in headless Chromium (`webtest/`).
- **Desktop site** (menu toggle): desktop pages don't push app installs at all; useful when the
  mobile page is stubborn (TikTok especially).
- **Embed view** (menu toggle): single posts open via the site's public embed page where one exists.
- **Instagram following** (⋮ → *Following*), native screens:
  - **Accounts**: every followed account with picture, name, NEW count and the result of the last
    refresh. The list only changes when you follow/unfollow/import — never because loading failed.
  - **Feed**: everyone's posts, newest first, with image, caption, date and NEW badge.
  - **Account**: header (bio, counts), Stories, all loaded posts.
  - Data comes from Instagram's own profile JSON (the request its web app makes), with the
    hidden-WebView page reading as fallback. Refreshes run only while these screens are open, one
    account at a time, and stop on rate limits. ⋮ → *Copy diagnostics* shows exactly what Instagram
    answered for each account.
  - Optional: log in to Instagram inside InstaView for more reliable loading and native stories.
    Without login, Stories opens the configurable viewer site (⋮ → *Story viewer…*).
  - Follow/unfollow from any Instagram profile via ⋮ → *Follow @user*; export/import as JSON.
- **No tracking**: requests to analytics/ads/telemetry hosts and the sites' own logging endpoints
  are blocked in every WebView ([`Privacy.kt`](app/src/main/java/dev/silas/instaview/Privacy.kt));
  redirect wrappers (`l.instagram.com/?u=`, `l.facebook.com`, `out.reddit.com`, …) are skipped;
  tracking parameters are stripped from every link you tap, share or open elsewhere; third-party
  cookies, `<a ping>`, `navigator.sendBeacon` and geolocation are off; DNT/GPC headers are sent;
  WebView metrics and Safe Browsing lookups to Google are disabled. The app itself has no
  analytics, no crash reporting and talks to no server of its own.
- Logins persist (cookies), fullscreen video and photo upload work.
- Links to other sites open in your normal browser.

## One-time setup (Android 12+)

Only the official apps can *verify* their domains, so Android won't route links to InstaView
automatically. Enable them once:

**App info → InstaView → Open by default → Add link → tick the entries you want.**

The app offers a shortcut on launch (and under ⋮ → *Link settings*). If an official app is
installed it may still win for its domains — disable or uninstall it.

## Build

```sh
./gradlew testDebugUnitTest assembleDebug   # app/build/outputs/apk/debug/app-debug.apk
cd webtest && npm ci && npx playwright install chromium && npm test   # overlay filter + privacy shim tests
```

CI builds debug and release APKs on every push and PR (workflow artifacts). Pushing a `v*` tag
creates a GitHub release with the APK attached. Set the repository secrets `SIGNING_KEYSTORE_B64`
(base64 of a PKCS12 keystore with alias `instaview`) and `SIGNING_PASSWORD` so every build is signed
with the same key and installs as an update; without them CI falls back to a throwaway debug key.
