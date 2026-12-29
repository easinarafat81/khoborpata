# খবরপাতা — Android (সংস্করণ 1.2.0, versionCode 3)

Native Kotlin Android অ্যাপ (Views, programmatic UI; শুধু Google login-এর জন্য
play-services-auth dependency)। APK ~৩.০MB।
Backend **live**: Cloudflare Worker `khoborpata-api` —
https://khoborpata-api.nsdnirob-93.workers.dev (nsdnirob.93 account; Patrika-র Worker অক্ষত)।
Google login **চালু**: Firebase Spark, nsdnirob.93 account, project-এর নাম khoborpata,
project ID `newspaper-tracker` (project limit-এর কারণে পুরোনো project repurpose করা)।

## Build

Gradle project কাঠামো তৈরি (`settings.gradle.kts`, `app/build.gradle.kts`), কিন্তু এই VM-এ
Gradle daemon চালু হলেও client-এর সঙ্গে যোগাযোগ ভেঙে যায় ("Could not dispatch a message to
the daemon" — Sitty Keyboard-এর BUILD-NOTES-এও একই সমস্যা নথিভুক্ত)। তাই প্রমাণিত manual পথ:

```bash
bash tools/build.sh   # unit test -> dependency AAR -> aapt2 -> kotlinc -> d8 -> zipalign -> apksigner
# APK: app/build/outputs/apk/debug/app-debug.apk
```

সাধারণ machine-এ Gradle থাকলে `gradle :app:assembleDebug :app:testDebugUnitTest`-ও চলবে।

`local.properties`-এ `sdk.dir` বসাতে হতে পারে, অথবা `ANDROID_HOME` env-ই যথেষ্ট।

## Data

- `app/src/main/assets/seed.json` — বান্ডল করা seed (backend-এর একই schema):
  `{generatedAt, configVersion, sources[], stories[], clusters[]}`
- বর্তমান seed backend ধারার তৈরি আসল `seed.json`-এর copy (২৯ ডিসেম্বর ২০২৬, ২২১টি খবর)।
  Backend seed বদলালে এই ফাইলটি আবার copy করে build করতে হবে।
- API: `API_BASE_URL` BuildConfig field-এ live Worker URL বসানো আছে
  (`https://khoborpata-api.nsdnirob-93.workers.dev`)।
  অ্যাপ `GET /api/home` থেকে একই schema-র JSON আনে, cache করে; ব্যর্থ হলে cache/seed fallback।
- বাইরের খবর: headline + summary + source + সময় + মূল লিংক। নিজের সাইট (`own:true`):
  `bodyText` native reader-এ পুরো পড়া যায়।

## Google login (চালু, v1.2.0)

- পথ: Play Services Auth (`GoogleSignIn`, play-services-auth 21.3.0) দিয়ে account বাছাই,
  তারপর Google ID token Firebase Auth REST (`accounts:signInWithIdp`) দিয়ে যাচাই করে
  Firebase UID সংরক্ষণ। নেট না থাকলে স্থানীয় login চলবে (UID খালি থাকবে);
  সার্ভার token ফিরিয়ে দিলে login ব্যর্থ দেখাবে।
- Login হলে নাম/email প্রোফাইলে দেখায়, logout আছে; guest mode আগের মতোই পুরো চলে।
- Web client ID ও Firebase API key build-এর সময় `app/google-services.json` থেকে
  BuildConfig-এ বসে (public client পরিচয়, secret নয়; code-এ হাতে লেখা নয়)।
- Manual build-এ dependency `tools/fetch-deps.py` Maven থেকে এনে `android/libs/`-এ রাখে
  (git-এ ওঠে না); `tools/merge-manifest.py` library manifest merge করে।
  Gradle build-এ একই dependency `app/build.gradle.kts`-এ ঘোষিত।
- ⚠️ আসল ফোনে login পরীক্ষা বাকি — account বাছাই পর্দা, Firebase যাচাই ও logout
  emulator/ফোন ছাড়া যাচাই হয়নি। GoogleSignIn API Google-এর কাছে deprecated
  (Credential Manager-ই নতুন পথ), তবে এখনো কাজ করে; পরে বদলানো যেতে পারে।

## গঠন

- `MainActivity.kt` — সব পাতা (onboarding, ৫ ট্যাব, drawer, search, খবর, তুলনা, সেটিংস), Light/Dark/Sepia,
  pull-to-refresh, অটো refresh (৫/১৫/৩০ মিনিট/বন্ধ), নতুন-খবর pill, অ্যাপ update dialog/download/install
- `Data.kt` — model, seed/API JSON parsing, filter/cluster/search/ranking + update manifest/refresh logic (unit-tested)
- `Prefs.kt` — SharedPreferences: follow/block/bookmark/history/theme/font/ছবি toggle (default বন্ধ)/
  refresh বিরতি/last-updated/config version
- `Api.kt` — `/api/home` fetch + cache/seed fallback, `/api/app-update` manifest + APK download
- `Auth.kt` — Google login (Play Services Auth) + Firebase Auth REST যাচাই, logout
- `ApkProvider.kt` — নিজস্ব FileProvider (AndroidX ছাড়া): শুধু `cacheDir/updates/*.apk` install-এর জন্য
- `Ui.kt` / `Theme.kt` — Material 3 token design system, Bornomala ফন্ট
  (`assets/fonts/Bornomala-Regular.ttf` + `Bornomala-Bold.ttf`, কেন্দ্রীয়ভাবে `Ui.text()` থেকে),
  gradient/glass bar/নরম shadow/inner highlight/shimmer skeleton/pull-refresh layout

## Final ধাপের নিয়ম (২৯ ডিসেম্বর ২০২৬)

- **ছবি default বন্ধ:** থাম্বনাইল লোড হয় না, খবর শুধু লেখায়। সেটিংসে "ছবি দেখান" চালু করলেই ছবি
  (memory cache + sampled decode)। পুরোনো সংস্করণে নিজে চালু করে থাকলে সেই পছন্দ থাকে।
- **খবর অটো আপডেট:** অ্যাপ খোলা থাকলে বিরতি অনুযায়ী `/api/home` যাচাই; নতুন খবর এলে
  "নতুন খবর এসেছে" pill; `configVersion` বদলালে admin পরিবর্তন সঙ্গে সঙ্গে sync।
  Pull-to-refresh ও "সর্বশেষ হালনাগাদ / অফলাইন তথ্য" নির্দেশ আছে। API না পেলে cache/seed চলবে।
- **অ্যাপ আপডেট:** চালুতে নীরব যাচাই + সেটিংসে "আপডেট দেখুন"। `GET /api/app-update` ->
  `{versionCode, versionName, apkUrl, notes, mandatory}` (apkUrl শুধু https)।
  নতুন version থাকলে dialog, অ্যাপের ভিতরে progressসহ download, তারপর install intent
  (নিজস্ব `ApkProvider`); unknown-sources অনুমতি না থাকলে সেটিংসে পাঠানো হয়।
  Manifest না পেলে/ভুল হলে চুপচাপ ব্যর্থ — বানানো update দেখানো হয় না।
- **Premium native look (CSS নয়):** token gradient (hero/header/প্রধান বোতাম), নরম বহুস্তর
  shadow, translucent glass top/bottom bar (content পেছনে হালকা দেখা যায়; Views-এ আসল
  backdrop blur নেই বলে ভারী bitmap-blur বসানো হয়নি — কম RAM ফোনের জন্য এটাই fallback),
  সূক্ষ্ম border + inner highlight, shimmer skeleton, fade/slide, কার্ড চাপে scale + ripple,
  scroll-এ header সংকোচন। System animation বন্ধ থাকলে animation/shimmer চলবে না।
