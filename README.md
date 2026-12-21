# A Social Viewer

Small Android app (Kotlin, one small AndroidX dependency) that opens social media links in a WebView,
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

## Navigation

- **Browse** and **Following** are the two tabs in the bottom bar; switching keeps each one's page and
  scroll position. The app icon opens the tab you used last.
- Posts opened from the feed or an account, and links from other apps, open in a viewer on top
  (back arrow); Back returns to where you came from.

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
- **Following on every network** (⋮ → *Following*), native screens, each network with its own reader:

  | Network   | How posts are read (no account needed)                                                 |
  |-----------|----------------------------------------------------------------------------------------|
  | Instagram | profile JSON requested from inside the profile page (Instagram's cookies, real browser), plus the page's own data |
  | TikTok    | profile page: embedded user data + the video list the page loads                       |
  | Threads   | profile page: the posts the page loads, name/picture from its meta tags                 |
  | Reddit    | old.reddit.com listing (server-rendered); the new site as fallback                      |
  | X         | X's public embed timeline (syndication.twitter.com)                                     |
  | Pinterest | the profile's RSS feed; the profile page as fallback                                    |
  | Facebook  | best effort: public page links (usually a login wall)                                  |

  - **Accounts** tab: every followed account, always, with network, picture, NEW count and the last
    refresh's result. Only follow/unfollow/import change the list.
  - **Feed** tab: all posts newest first, with a filter per network.
  - Refreshes run only while these screens are open. Different networks are read in parallel (up to
    3 at once); within one network accounts go one at a time, 4 s apart, least recently refreshed
    first, at most 20 per network per automatic run. A rate limit pauses that network for 30 min
    (doubling up to 6 h if it repeats). ⋮ → *Copy diagnostics* shows what each site answered.
  - Optional login per network inside A Social Viewer (⋮ → *Log in to a network…*) makes reading more reliable.
  - **Instagram stories**: during refreshes, each followed Instagram account is looked up on the
    configured story viewer site in a hidden WebView (username typed in automatically, result page
    read by [`viewerstories.js`](app/src/main/assets/viewerstories.js)). Accounts with stories appear
    in a row at the top of the feed (coloured ring = unseen) and get a badge in the Accounts list;
    tapping plays them in the app's own player. One account at a time, every 15 min at most, paused
    after a viewer-site limit. The viewer site sees the usernames checked; switch it off with
    ⋮ → *Check stories (via viewer site)*. Logged in to Instagram, the Stories button can also use
    Instagram's own stories.
- **No tracking**: requests to analytics/ads/telemetry hosts and the sites' own logging endpoints
  are blocked in every WebView ([`Privacy.kt`](app/src/main/java/dev/silas/socialviewer/Privacy.kt));
  redirect wrappers (`l.instagram.com/?u=`, `l.facebook.com`, `out.reddit.com`, …) are skipped;
  tracking parameters are stripped from every link you tap, share or open elsewhere; third-party
  cookies, `<a ping>`, `navigator.sendBeacon` and geolocation are off; DNT/GPC headers are sent;
  WebView metrics and Safe Browsing lookups to Google are disabled. The app itself has no
  analytics, no crash reporting and talks to no server of its own.
- Logins persist (cookies), fullscreen video and photo upload work.
- Links to other sites open in your normal browser.

## One-time setup (Android 12+)

Only the official apps can *verify* their domains, so Android won't route links to A Social Viewer
automatically. Enable them once:

**App info → A Social Viewer → Open by default → Add link → tick the entries you want.**

The app offers a shortcut on launch (and under ⋮ → *Link settings*). If an official app is
installed it may still win for its domains — disable or uninstall it.

## Build

```sh
./gradlew testDebugUnitTest assembleDebug   # app/build/outputs/apk/debug/app-debug.apk
cd webtest && npm ci && npx playwright install chromium && npm test   # overlay filter + privacy shim tests
```

CI builds debug and release APKs on every push and PR (workflow artifacts). Pushing a `v*` tag
creates a GitHub release with the APK attached. Set the repository secrets `SIGNING_KEYSTORE_B64`
(base64 of a PKCS12 keystore with alias `socialviewer`) and `SIGNING_PASSWORD` so every build is signed
with the same key and installs as an update; without them CI falls back to a throwaway debug key.
