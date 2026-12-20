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
- **Following** (⋮ → *Follow @user* on any profile, ⋮ → *Following* for the list): a follow list kept
  only on the device, no account needed. Tap opens the profile, **Stories** opens Instagram stories
  (Instagram shows those only when you're logged in inside InstaView). Export/import as JSON.
  Followed accounts also appear on the start page.
- **Feed** (⋮ → *Following* → Feed tab): the latest posts of everyone you follow, newest first, with
  thumbnail, caption snippet, date and a NEW badge; tap an account (Accounts tab) for just its posts.
  Posts appear right after following, not only new ones. Up to 30 posts per account are kept on the device.
- **How the feed is filled** (only while the Following screen is open, never in the background): a
  hidden WebView loads each followed public profile — one at a time, 4 s apart, images off. It reads
  the post links on the page ([`extract.js`](app/src/main/assets/extract.js)) and the JSON the page
  loads itself ([`capture.js`](app/src/main/assets/capture.js), via androidx.webkit document-start
  scripts) for exact dates, captions and thumbnails. No extra requests, nothing leaves the device.
  Dates otherwise come from post ids (Instagram/Threads shortcodes, TikTok, X) or the page.
  Works best for Instagram, TikTok, Threads, Reddit and Pinterest; X shows little when logged out,
  Facebook isn't supported.
- **Instagram stories**: Instagram shows them only when logged in. The Stories button therefore opens a
  configurable **story viewer** site (Following → ⋮ → *Story viewer…*, default storiesig.info) and types
  the username into its search box; use `{user}` in the address for sites with one page per account.
  Leave it empty to use Instagram's own stories page (log in inside InstaView). The viewer site sees
  which accounts you look up. ⋮ → *Report page structure…* summarises any page's forms, media and
  link patterns, for adding support for new sites.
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
creates a GitHub release with the APK attached. The release APK is signed with the CI runner's
throwaway debug key, so each release has a different signature: uninstall before updating, or
add a real signing key.
