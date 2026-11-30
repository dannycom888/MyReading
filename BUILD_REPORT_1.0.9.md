# My Reading v1.0.9 — Build Report

Two user-requested features, shipped together. Direction note: the
user's original words for Feature 1 were "书架向左拨回到文件夹",
clarified mid-task — the finger starts at the left and travels
LEFT → RIGHT, like pulling the previous screen back in from the
left edge. The gesture shipped is the clarified RIGHTWARD swipe;
a leftward swipe deliberately does nothing.

## Feature 1 — Shelf right-swipe = Back

- **Decision (pure, unit-tested):** `model/ShelfGesture.kt` —
  `ShelfGesture.isRightSwipe(dxPx, dyPx, vxPxPerSec, vyPxPerSec, density)`.
  Qualifies when the gesture is rightward (dx > 0), predominantly
  horizontal (|dx| > 1.5 × |dy| — the same dominance factor as the
  reader's swipe rule), and either:
  - distance branch: dx ≥ 48 dp (any speed), or
  - flick branch: dx ≥ 24 dp with release velocity ≥ 275 dp/s
    rightward and itself horizontally dominant (|vx| > 1.4 × |vy|,
    the CurlGesture velocity factor).
- **Why scrolling can't fire it:** both shelf views (GridView at
  root/search, ListView inside a folder) scroll vertically only,
  so the scroll-conflict case is a mostly-vertical drag — excluded
  by the 1.5× dominance rule. A horizontal drag is never consumed
  by these views for scrolling, so the distance branch needs no
  velocity condition (mirrors ReaderActivity's existing swipe rule).
- **Wiring (`ui/MainActivity.dispatchTouchEvent`):** observe-only.
  A gesture becomes a candidate only when its DOWN lands on a
  visible shelf view (top bar and search field are excluded;
  dialogs/menus are separate windows and never reach this code).
  Taps, long-presses and vertical scrolling pass through
  untouched; a second finger cancels candidacy. On UP, if the
  gesture qualifies AND `shelfBack()` actually navigates, the UP
  is swallowed and an ACTION_CANCEL is dispatched instead, so the
  cell under the finger can't also fire its click against the
  view just left.
- **Back-semantics mapping:** the navigation is literally the
  system Back button's shelf logic, extracted verbatim into
  `MainActivity.shelfBack(): Boolean` and shared by both:
  - search active → clear the search (back to the view it covered);
  - inside a folder → up to the parent folder (root for a
    first-level folder);
  - at the root folder list → no step exists: the flick is a
    no-op and, unlike the Back button, never exits the app.
- **Tests:** `ShelfGestureTest` — 9 tests (distance branch incl.
  exact-threshold, flick branch incl. ±1 px/s boundaries,
  leftward/rightward exclusion, vertical scroll with drift,
  diagonal dominance boundary, tap, density scaling at 1/2/3).

## Feature 2 — Translation pronunciation （翻译发音）

- **UI:** the translation popup's 原文 and 译文 section headers
  each gain a right-aligned 「🔊 发音」 text button (blue, popup's
  link style). The original's button works immediately; the
  translation's stays disabled (dimmed) until a translation
  actually lands — there is nothing to pronounce before that or
  after a failure.
- **Language per side (pure, unit-tested):**
  `TranslateLogic.speechLangFor(text)` decides from the text
  itself with the same LangDetect rule as translation direction:
  Chinese-dominant → `zh-CN`, otherwise → `en`. By construction
  the original is spoken in the direction's source language and
  the translation in its target language (pinned by a test that
  cross-checks `directionFor` both ways).
- **Speaking (`ReaderActivity.speakAloud`):** reuses the app's
  existing TTS plumbing (`ensureTtsReady`, engine, voice list).
  It sets the engine language to the text's language and picks a
  voice of that language — the user's saved voice when it is one
  (the voice picker only saves Chinese voices), else the first
  matching voice the engine offers.
- **Book-TTS safety (the safer of the two designs — stop, don't
  queue):** if book reading is playing, it is stopped first —
  exactly what the voice picker's previews already do. The
  pronunciation utterance carries the dedicated id
  `SPEAK_ID = "translate-speak"`, which the utterance listener
  now ignores in both onDone and onError (same guard as
  PREVIEW_ID): it never advances a page and never touches the
  `ttsPlaying` state. The one real leak — the engine's language/
  voice stays switched after pronunciation — is closed from the
  other side: every book utterance re-asserts the book's own
  language and saved voice (`applyBookTtsSettings()`, factored
  out of `setupTts()` and now called at the head of
  `speakCurrentPage()` / `speakScrollFrom()`), so book reading
  can never inherit the pronunciation language, with no callback
  races to restore it.
- **No voice ⇒ not silence:** if `setLanguage` reports
  LANG_MISSING_DATA / LANG_NOT_SUPPORTED (or the speak attempt
  throws), the user gets the `speak_no_voice` toast — the same
  "install voice data in system Settings → Text-to-speech"
  guidance pattern as the existing `voice_no_chinese` hint. A
  missing TTS engine surfaces the pre-existing `tts_no_engine`
  toast via `ensureTtsReady`. New strings `speak` / `speak_no_voice`
  in both zh and en resources.
- **Tests:** `TranslateTest` +2 (15 total): speechLangFor on
  Chinese/English words and passages, and its agreement with
  `directionFor` for both selection directions.

## Release facts (independently verified after the build)

- Release: https://github.com/dannycom888/MyReading/releases/tag/v1.0.9
- APK: `MyReading-1.0.9.apk`, **12,129,422 bytes**
- SHA-256: `91eb35b8120285e7e890a3d8b80e424434b7bda07cc477f401960706f7acbfbf`
  (GitHub asset digest matches the local file)
- Package `com.dannycom888.myreading`, versionCode **10** /
  versionName **1.0.9**
- Signing cert SHA-256 `1336ee0aefc229c3f0e6c025060ec0267825dbfc83f8799c3981dd74ea2befcc`
  (shared keystore, unchanged)
- Permissions: **INTERNET only** (unchanged from v1.0.8)
- Tests: **184, 0 failures / 0 errors / 0 skipped** (173 v1.0.8
  baseline + 9 ShelfGestureTest + 2 TranslateTest);
  `:app:assembleRelease` + `:app:lintVitalRelease` green
- Git: version commit `25cea4f` on master (this report follows in
  its own commit, per the established pattern)

## Device checks still owed by the user

- Inside a folder, swipe left→right: returns to the folder list;
  at the root the same swipe does nothing (and does not exit).
- In search results, the swipe clears the search like Back does.
- Vertical scrolling and tap/long-press on the shelf feel
  unchanged (the observer must not eat or delay them).
- Translation popup: 🔊 beside a Chinese selection speaks
  Chinese, beside its English translation speaks English (and
  vice versa); with book TTS playing, a pronunciation tap stops
  the book reading and the next 朗读 starts in the book's own
  language/voice.
