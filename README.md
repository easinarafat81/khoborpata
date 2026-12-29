# খবরপাতা — v1.3.0 (deploy live, Google login চালু)

অল-ইন-ওয়ান বাংলা নিউজ অ্যাপ। Easin prototype v3 অনুমোদন করেছেন ২৯ ডিসেম্বর ২০২৬।
তাঁর নিজের সার্ভার/VPS/domain/payment card নেই — পুরো নকশা ফ্রি serverless।

## Architecture

- **Backend:** Cloudflare Workers (API + cron ingestion) + D1 + KV — ফ্রি tier।
  আলাদা Worker `khoborpata-api`, আলাদা D1 `khoborpata-db`, আলাদা KV।
  **Deploy live** Easin-এর **nsdnirob.93** Cloudflare account-এ:
  https://khoborpata-api.nsdnirob-93.workers.dev (admin: `/admin`, cron প্রতি ১৫ মিনিটে ingestion)।
  ⚠️ ওই account-এর আগের Patrika Pro license Worker (`patrika-pro-license`) ও অন্য Worker একদম ছোঁয়া যাবে না।
- **Login:** Firebase Spark (ফ্রি, card লাগে না), nsdnirob.93 account-এ।
  Project-এর নাম **khoborpata**, project ID **`newspaper-tracker`** (project limit-এর কারণে
  পুরোনো Newspaper Tracker project ফিরিয়ে repurpose করা; ID বদলানো যায় না)।
  Google provider চালু, Android app `com.khoborpata.app`, SHA-1/256 যোগ করা,
  `google-services.json` আছে `android/app/`-এ। অ্যাপে Google login চালু
  (Play Services Auth + Firebase Auth REST যাচাই); FCM push এখনো বাকি।
- **Android:** native Kotlin (Flutter নয়), Views; UI নিজস্ব, শুধু Google login-এর জন্য
  play-services-auth dependency (manual build-এ `android/tools/fetch-deps.py` আনে)।
  Version **1.3.0 (versionCode 5)**, APK ~৩.০MB (Bornomala ফন্ট + login libraryসহ)।
- **খবরের নিয়ম:** বাইরের পত্রিকা headline + অটো সামারি + source + মূল লিংক; পুরো লেখা কপি নয়।
  "পুরো খবর পড়ুন" চাপলে মূল পত্রিকার আসল পাতা অ্যাপের ভিতরে in-app browser-এ অপরিবর্তিত খোলে।
  নিজের তিন সাইট (দরকারপাতা, প্রত্নালাপ, আমদানি রপ্তানি) native reader-এ পুরো।

## এখনকার অবস্থা (২৯ ডিসেম্বর ২০২৬)

- Backend unit test **23/23 pass**, Android unit test **12/12 pass**।
- Seed: **২৩২ খবর, ১৩ cluster** (`backend/seed.json`, অ্যাপে বান্ডল করা একই seed)।
  রাইজিংবিডি এই network থেকে 403 (Cloudflare challenge) — bypass করা হয়নি।
  সমকাল/ইত্তেফাক sitemap URL যাচাই বাকি (config-এ TODO, disabled)।
- Android APK: `android/app/build/outputs/apk/debug/app-debug.apk` (৩,১১৩,৪৬৩ byte, debug sign)।
  Gradle `assembleDebug` এই VM-এ daemon সমস্যায় চলেনি — manual পথে build (`android/tools/build.sh`);
  Gradle কাঠামো তৈরি আছে, সাধারণ machine-এ যাচাই বাকি।
  ⚠️ Manual build এখন স্থায়ী debug keystore ব্যবহার করে (`android/app/build/persistent-debug.keystore`)।
  সব ভবিষ্যৎ build-এ একই signing key লাগবে, নইলে আগের APK-র ওপর update install হবে না।
- Emulator নেই বলে আসল screenshot যাচাই হয়নি; `android/design-preview/`-এর ছবি design preview,
  আসল screenshot নয়। **Easin-এর ফোনে install করে দেখা বাকি**।

## Final ধাপে যা যোগ হয়েছে (২৯ ডিসেম্বর)

- **থাম্বনাইল ছাড়া খবর:** default-এ কোনো ছবি লোড হয় না (ডেটা বাঁচে, দ্রুত খোলে)।
  সেটিংসে "ছবি দেখান" switch চালু করলেই কেবল ছবি আসবে; পছন্দ মনে থাকে।
  ছবিহীন কার্ড typographic editorial ডিজাইনে (বিভাগ label → headline → সামারি → source/সময়)।
- **Bornomala ফন্ট** পুরো অ্যাপে (Regular/Bold বান্ডল করা; in-app browser-এ মূল পত্রিকার ফন্টই থাকে)।
- **Premium native look (CSS নয়):** gradient hero/header/বোতাম, নরম বহুস্তর shadow,
  glass translucent top/bottom bar, সূক্ষ্ম border + inner highlight, shimmer skeleton,
  পর্দা বদলে fade/slide, কার্ড চাপে scale/ripple, scroll-এ header সংকোচন।
  সৎ সীমা: Android Views-এ আসল backdrop blur নেই; ভারী bitmap-blur কম RAM ফোনে
  ক্ষতিকর বলে translucent glass-ই রাখা হয়েছে।
- **অটো সামারি:** প্রতিটি খবরে "এক নজরে" কার্ড (extractive algorithm, খরচ শূন্য;
  Workers AI ঐচ্ছিক স্তর code-এ আছে, deploy + admin toggle-এর পর চালু হতে পারে)।
  নিজের সাইটে পূর্ণ সামারি; বাইরের খবরে feed description পাতলা বলে সীমিত সামারি চিহ্নিত।

## অটো আপডেট কিভাবে কাজ করবে

### খবর অটো আপডেট
- অ্যাপ খোলা থাকলে সেটিংসের বিরতি অনুযায়ী (৫/১৫/৩০ মিনিট/বন্ধ, default ১৫) নিজে থেকে
  নতুন খবর টানবে; pull-to-refresh-ও আছে। Background-এ timer বন্ধ থাকে।
- নতুন খবর এলে "নতুন খবর এসেছে" pill; "সর্বশেষ হালনাগাদ" সময় হোম/সর্বশেষ/সেটিংসে।
- `/api/config`-এর `configVersion` বদলালে admin পরিবর্তন (source on/off, pin, takedown)
  sync হয়; config-এ `lastIngestionAt`-ও থাকে।
- Backend live বলে অ্যাপ live API থেকেই খবর টানে; নেট/API না পেলে seed/cache fallback
  ও "অফলাইন তথ্য" দেখায়।

### অ্যাপ অটো আপডেট
- অ্যাপ চালুতে নীরবে ও সেটিংসের "আপডেট দেখুন" বোতামে `GET /api/app-update` manifest যাচাই:
  `{versionCode, versionName, apkUrl, notes, mandatory}`।
- নতুন version থাকলে dialog (version + কী নতুন), অ্যাপের ভিতরেই progressসহ APK download,
  তারপর install পর্দা (নিজস্ব FileProvider; unknown sources অনুমতি লাগলে সেটিংসে পাঠায়)।
- Manifest না পেলে/ভুল হলে চুপচাপ ব্যর্থ — বানানো update দেখায় না।
- **নতুন version প্রকাশের ধাপ**: একই signing key দিয়ে APK build → https
  hosting-এ APK রাখা → admin API দিয়ে manifest-এ নতুন versionCode/apkUrl বসানো
  (`POST /api/admin/app-update`, token-সুরক্ষিত; বিস্তারিত `backend/README.md`)।
  Worker নিজে APK রাখে না, manifest শুধু লিংক দেয় — hosting বাছাই বাকি সিদ্ধান্ত।

## Deploy অবস্থা (হয়ে গেছে)

1. Cloudflare (nsdnirob.93): `khoborpata-api` Worker + D1 `khoborpata-db` + KV deploy live,
   cron ingestion চলছে, admin token secret বসানো (code-এ নেই)।
2. Firebase (nsdnirob.93): project khoborpata (ID `newspaper-tracker`), Google provider চালু,
   Android app register ও SHA fingerprint যোগ, `google-services.json` অ্যাপে।
3. অ্যাপের `API_BASE_URL`-এ live Worker URL বসানো; Google login চালু (v1.2.0)।

## বাকি কাজ

- ফোনে install + চোখে যাচাই (glass bar, pull gesture, Bornomala line-height, install flow)।
- Google login আসল ফোনে পরীক্ষা (account বাছাই, Firebase যাচাই, logout); FCM push বাকি।
  Guest mode আগের মতোই পুরো চলে।
- সমকাল/ইত্তেফাক/বাংলানিউজ২৪ sitemap যাচাই, রাইজিংবিডি 403-এর অবস্থা Worker থেকে দেখা।
- Source-গুলোর ToS/অনুমতি যাচাই (audit-এর বাকি কাজ)।
- Workers ফ্রি CPU (10ms) সীমা live ingestion-এ মেপে যাচাই।
- Release signing key ও APK hosting বাছাই; Play প্রকাশের পথ (card নেই) আলাদা সিদ্ধান্ত।
- ধাপ ২: অডিও ব্রিফিং, আবহাওয়া, নামাজের সময়, widget, চাকরি বিভাগ।
