# খবরপাতা — গভীর Audit (v1.3.0)

- **তারিখ:** ২৯ ডিসেম্বর ২০২৬, দুপুর ~১:৪০–২:০০ (Asia/Dhaka)
- **পরিধি:** শুধু পড়া — কোনো কোড বদলানো হয়নি। Android (`android/app/src/main/java/com/khoborpata/app/*.kt`), backend (`backend/src/*.js`), README, manifest/gradle, ৩টি ফোন screenshot, live API (curl)।
- **সতর্কতা:** audit চলাকালে কোড সমান্তরালে বদলাচ্ছিল (MainActivity ২৩৭১ → ২৫২৩ লাইন, version 1.2.1/code 4 → **1.3.0/code 5**)। লাইন নম্বর audit শেষের অবস্থার কাছাকাছি; screenshot পুরোনো সংস্করণের (কিছু সমস্যা কোডে ইতিমধ্যে ঠিক হয়েছে — যেখানে তা হয়েছে, আলাদা করে বলা আছে)।
- **Live প্রমাণ (১৩:৪১):** `/api/home` 200, ৪৯ খবর, ১০ cluster, uncompressed ৮১KB, gzip-এ ~১৭KB; `/api/config` 200 (configVersion 3, ৬৪ জেলা, ১৫ বিভাগ, lastIngestionAt ১৩:৩০); `/api/latest?limit=100` ১০০ খবর; `/api/sources` রাইজিংবিডি HTTP 403, বাকি enabled source সফল; `/api/app-update` versionCode 4 / 1.2.1 (GitHub release APK); ভুল route/category/story/cluster → 404, `/api/search` q ছাড়া → 400, admin token ছাড়া → 401। Backend unit test চালিয়ে দেখা: **22/23 pass, 1 fail** (README-তে 23/23 দাবি)।

## সারসংক্ষেপ

কাঠামো ভালো: native Kotlin, token-ভিত্তিক ৩ থিম, Bornomala, guest-first, in-app browser-এ মূল পাতা, backend-এ headline+summary+link নিয়ম, admin token, takedown, cluster, extractive summary। কিন্তু **অ্যাপ আর backend-এর মধ্যে বড় ফাঁক** আছে: অ্যাপ শুধু `/api/home` আর `/api/app-update` ডাকে — ফলে নিজের সাইটের পুরো লেখা আসে না, সর্বশেষ/বিভাগ/search/সংরক্ষিত সবই মাত্র ~৪৯ খবরের মধ্যে আটকে, সংখ্যাগুলো ভুল দেখায়। এর বাইরে scroll অবস্থান হারানো, জেলা শনাক্তকরণ দুর্বল, admin পাতায় XSS, আর নানা ছোট-মাঝারি UX/লেখার ভুল।

গুরুত্ব অনুযায়ী: **বড়** = মূল ফিচার ভাঙা/ভুল তথ্য/নিরাপত্তা, **মাঝারি** = ব্যবহারে কষ্ট বা আংশিক ভুল, **ছোট** = পলিশ/লেখা।

---

## বড় সমস্যা

### ১. নিজের সাইটের পুরো লেখা native reader-এ আসে না
- **কোথায়:** `backend/src/app.js:36-54` (slimStory: `bodyText: null` সবসময়), `Api.kt:68-88` (শুধু `/api/home` + `/api/app-update`), `MainActivity.kt:2038` articleView (bodyText খালি হলে summary)
- **প্রমাণ:** live home-এ own ১০ খবরের একটিতেও bodyText নেই; অথচ `/api/story/:id`-তে একই খবরের body ৭৪৫০ অক্ষর আছে। অ্যাপ ওই route কখনো ডাকে না। ফলে দরকারপাতা/প্রত্নালাপের লেখা অ্যাপে শুধু ~২৮০ অক্ষরের summary — "native reader-এ পুরো লেখা" প্রতিশ্রুতি ভাঙা।
- **ঠিক:** article খুললে own খবরের জন্য `/api/story/:id` টেনে body বসানো (cacheসহ), loading অবস্থা দেখানো।

### ২. অ্যাপ মাত্র ~৪৯ খবরে আটকে; বাকি route অব্যবহৃত
- **কোথায়:** `backend/src/app.js:133-165` (home = সর্বশেষ ২০ + own ১০ + cluster সদস্য), অ্যাপের সব পাতা `visible()` = ওই feed
- **প্রমাণ:** DB-তে বিভাগ-হিসাবে মোট ~৪৮৩ খবর (home-এর `categories[].count`), অ্যাপে ৪৯। সর্বশেষ পাতায় "৪৯টি খবর", বিভাগ কার্ডে জাতীয় ১৯ (আসল ১৪৬), পত্রিকা সারিতে জাগো ১৬ (আসল অনেক বেশি)। `/api/latest`, `/api/categories/:id`, `/api/search`, `/api/config`, `/api/sources`, `/api/cluster/:id` অ্যাপ ব্যবহারই করে না।
- **ঠিক:** সর্বশেষ/বিভাগ/জেলা/পত্রিকা/search পাতায় সংশ্লিষ্ট route + pagination; সংখ্যা backend count থেকে।

### ৩. সংরক্ষিত ও ইতিহাসের খবর নীরবে হারিয়ে যায়
- **কোথায়:** `MainActivity.kt:1627` savedView (`prefs.bookmarks.mapNotNull { story(it) }`), `Prefs.kt:40-47` (শুধু id সংরক্ষণ)
- **প্রমাণ:** bookmark করা খবর home-এর ৪৯ থেকে বেরিয়ে গেলেই (কয়েক ঘণ্টায়) সংরক্ষিত পাতা থেকে উধাও, খালি অবস্থায় লেখা "কোনো খবর সংরক্ষিত নেই" — মিথ্যা। ইতিহাসও একই। Bookmark-এর ক্রমও HashSet-এর এলোমেলো ক্রম, সংরক্ষণের সময় অনুযায়ী নয়।
- **ঠিক:** bookmark/history-তে খবরের snapshot (title/source/time/url) রাখা, অথবা id দিয়ে `/api/story/:id` টানা; ক্রমসহ সংরক্ষণ।

### ৪. Admin পাতায় XSS — feed-এর title সরাসরি innerHTML
- **কোথায়:** `backend/src/admin-page.js:56-68`
- **প্রমাণ:** story title, source name, mapping key, push title escape ছাড়া `innerHTML`-এ বসে। কোনো পত্রিকার headline-এ `<img onerror=...>` থাকলে admin-এর browser-এ চলবে, আর token `sessionStorage`-এ আছে (`admin-page.js:44-46`) — token চুরি সম্ভব।
- **ঠিক:** সব মান escape/textContent; token sessionStorage-এর বদলে শুধু memory-তে রাখা বিবেচনা।

### ৫. জেলা খবর প্রায় আসে না (screenshot-এর মূল অভিযোগ)
- **কোথায়:** `backend/src/normalize.js` detectDistrict (title+summary-তে জেলার নামের substring মিল), `MainActivity.kt:1244` home জেলা সেকশন
- **প্রমাণ:** live home ৪৯ খবরে district আছে মাত্র ১১টিতে, তাও ৫ জেলার; নোয়াখালী/পটুয়াখালী শূন্য — screenshot-এ দুইবারই খালি। কারণ: উপজেলা/এলাকার নামে খবর হলে ধরা পড়ে না, sitemap খবরে summary নেই বলে শুধু title, আর home-এ জেলার খবর আলাদা করে টানাও হয় না।
- **ঠিক:** উপজেলা→জেলা অভিধান, URL path-এর জেলা অংশ, home-এ followed জেলার খবর নিশ্চিত করা / জেলা পাতায় `/api/latest?district=`।

### ৬. "আমদানি-রপ্তানি ও কাস্টমস" বিভাগ সবসময় শূন্য + slug অমিল
- **কোথায়:** `backend/src/normalize.js:69-79` mapCategory (raw category → path → title ক্রমে haystack), `Data.kt:198-206` categoryBn
- **প্রমাণ:** live-এ trade-customs count **০**, `/api/categories/trade-customs` খালি। কারণ raw category/path আগে মিলে গেলে title-এর trade শব্দ আর দেখা হয় না। আবার অ্যাপের categoryBn-তে `trade-customs` slug-ই নেই (আছে `import-export-customs/customs/trade`) — কখনো ওই slug এলে কার্ডে ইংরেজি "trade-customs" দেখাবে, বিভাগ filter/follow মিলবে না।
- **ঠিক:** categoryBn-তে `trade-customs` যোগ; mapCategory-তে title-এর শক্তিশালী শব্দ (কাস্টমস/বন্দর/আমদানি) raw-এর আগে বা ওজন দিয়ে বিচার।

### ৭. প্রতিটি interaction-এ scroll অবস্থান হারায়
- **কোথায়:** `MainActivity.kt:520` render() — পুরো ScrollView নতুন করে তৈরি
- **প্রমাণ:** bookmark চাপ, follow/block toggle, জেলা chip, filter chip, থিম/ফন্ট বদল, refresh সফল — সবকিছুতেই পাতা একদম ওপরে লাফ দেয়। লম্বা সর্বশেষ/বিভাগ/onboarding জেলা তালিকায় একাধিক বাছাই করা যন্ত্রণা। পড়তে থাকা article refresh-এ rebuild হয়, খবর feed থেকে বেরিয়ে গেলে "খবরটি পাওয়া যায়নি"।
- **ঠিক:** scrollY সংরক্ষণ/ফেরত, অথবা শুধু বদলানো অংশ update।

### ৮. ব্রেকিং strip ভুল খবর দেখায়; admin pin কাজ করে না
- **কোথায়:** `MainActivity.kt:1257` (`feed.clusters.firstOrNull()`-এর শেষ খবর), backend `app.js:134-136,153` breakingId পাঠায় কিন্তু অ্যাপ পড়ে না (`Data.kt` Feed-এ breakingId নেই)
- **প্রমাণ:** "ব্রেকিং" লেবেলে ঘণ্টা পুরোনো cluster-খবর আসতে পারে; admin থেকে pin করলেও অ্যাপে বদলাবে না। একই খবর নিচের সর্বশেষ/cluster-এ আবারও থাকে।
- **ঠিক:** breakingId parse করে সেটাই দেখানো; pin না থাকলে সত্যিকারের টাটকা হলেই "ব্রেকিং" লেবেল।

### ৯. Backend test ১টি fail; README-র দাবি পুরোনো
- **কোথায়:** `backend/test/summary.test.js` ("তথ্য কম হলে limited=true…" — কাটা বাক্যের শেষে `...` আশা করে, এখন `।` আসে), `README.md:1,21,28` (v1.2.0/code 3, 23/23), `android/README.md:1`, `backend/README.md:5` ("Deploy এখনো হয়নি" — অথচ live), `backend/src/worker.js:1`, `backend/wrangler.toml:1`, `backend/src/config.js:93-99` (0.1.0-mvp)
- **ঠিক:** test বা summary আচরণ যেটা ঠিক সেটা মেলানো; README/version হালনাগাদ (1.3.0/code 5, live manifest 1.2.1/code 4)।

---

## মাঝারি সমস্যা

### ১০. Glass bar-এর ভেতর দিয়ে পেছনের লেখা দেখা যায় (screenshot ১–৩)
- **কোথায়:** `Ui.kt:136-152` glassBackground, `MainActivity.kt:520` render (content bar-এর পেছনে scroll)
- **প্রমাণ:** screenshot-এ top ও bottom bar দুটোতেই পেছনের লেখা ভেসে উঠে nav label-এর সঙ্গে মিশেছে। বর্তমান কোডে bottom bar অস্বচ্ছ করা হয়েছে (ভালো), কিন্তু top bar এখনো alpha 238–242 — হালকা bleed থাকবেই।
- **ঠিক:** top bar-ও পুরো অস্বচ্ছ, অথবা content bar-এর নিচ থেকে শুরু।

### ১১. Snackbar কনটেন্ট ঢেকে দেয়, nav-এর গায়ে লাগে (screenshot ১)
- **কোথায়:** `MainActivity.kt:407-436` (bottom margin 96dp)
- **প্রমাণ:** "অফলাইন তথ্য…" বার সেটিংসের সারি ঢেকে দিয়েছে, নিচে nav label-এর সঙ্গে overlap। ৩.২ সেকেন্ড থাকে, swipe-এ সরানো যায় না।
- **ঠিক:** nav-এর প্রকৃত উচ্চতা মেপে margin, ছোট বার্তা, swipe dismiss।

### ১২. Pull-to-refresh indicator app bar-এর পেছনে লুকানো
- **কোথায়:** `Ui.kt:485-583` PullRefreshLayout (indicator topMargin 8dp), render-এ appBar overlay
- **প্রমাণ:** টানলে indicator ওপরের ৬৪dp bar-এর পেছনে থাকে — ব্যবহারকারী দেখতেই পায় না। পাতার ওপরে থাকা অবস্থায় cluster slider/chip-এর আড়াআড়ি swipe-ও pull হিসেবে ধরা পড়তে পারে (dy>12dp হলেই intercept)।
- **ঠিক:** indicator-এর topMargin bar-এর নিচে; horizontal gesture-এ intercept না করা।

### ১৩. বড় ফন্টে (১৪০% + system font scale) layout ভাঙার ঝুঁকি
- **কোথায়:** `Ui.kt:188-210` (textSize = sp × fontScale; system fontScale-ও sp-তে গুণ হয় — দ্বিগুণ), `MainActivity.kt:520` (top padding স্থির 68dp, bottom 100dp), `757` bottomNav (৫ tab, label wrap সুরক্ষা নেই), font preset সারি (৪ chip, wrap/scroll নেই), `Ui.kt:370` logoMark (স্থির dp বাক্সে বড় sp লেখা)
- **প্রমাণ:** screenshot-এই preset chip প্রায় ধার ঘেঁষে; ১৪০%-এ app bar-এর subtitleসহ উচ্চতা 68dp ছাড়িয়ে প্রথম কার্ড ঢাকবে, bottom nav-এর label কাটা/দুই লাইন হতে পারে, "সংরক্ষিত" label ছোট পর্দায় চাপা পড়বে।
- **ঠিক:** bar উচ্চতা মেপে padding; label maxLines+ellipsis; preset chip scroll/wrap।

### ১৪. Android 15 (targetSdk 35) edge-to-edge: insets handling নেই
- **কোথায়:** `android/app/build.gradle.kts` targetSdk 35, কোডে WindowInsets/fitsSystemWindows কোথাও নেই, `themes.xml` স্থির light রঙ
- **প্রমাণ:** Android 15-এ edge-to-edge বাধ্যতামূলক — status/navigation bar-এর নিচে content ঢুকে যেতে পারে। Dark/sepia থিমেও splash/windowBackground হালকা (#F7F9FC) — ঝলক।
- **ঠিক:** insets padding; থিম অনুযায়ী window background।

### ১৫. Onboarding: বাছাইয়ে scroll লাফ, skip নেই, back-এ app বন্ধ
- **কোথায়:** `MainActivity.kt:1140-1225`, `375` back()
- **প্রমাণ:** ৬৪ জেলার chip চাপলেই render → ওপরে লাফ; ধাপ ১–২-এ "এড়িয়ে যান" নেই; ধাপ ২/৩ থেকে system back চাপলে আগের ধাপ নয়, app বন্ধ। জেলা খোঁজার search নেই। পত্রিকা ধাপে রাইজিংবিডি (403, খবর নেই) ও আমদানি রপ্তানি (০ খবর) follow করার মতো করে দেখায়।
- **ঠিক:** chip toggle-এ scroll ধরে রাখা, skip, back = আগের ধাপ।

### ১৬. Drawer-এ অনুমান করে নোয়াখালী
- **কোথায়:** `MainActivity.kt:860`
- **প্রমাণ:** কোনো জেলা follow না করলেও drawer-এ "আমার জেলা: নোয়াখালী" দেখায় — ব্যবহারকারী বাছেনি। Drawer প্রস্থ স্থির 312dp — 320dp পর্দায় প্রায় পুরোটা ঢেকে যায়। বিভাগ/জেলা/পত্রিকা item কখনো selected দেখায় না।
- **ঠিক:** follow না থাকলে ওই অংশ বাদ/বাছাইয়ের লিংক; প্রস্থ পর্দার ৮৫% সর্বোচ্চ।

### ১৭. Search শুধু home-এর ৪৯ খবরে; ফাঁকা query-তে "সব খবর" মিথ্যা
- **কোথায়:** `MainActivity.kt:1918` searchView, `Data.kt:122-129`
- **প্রমাণ:** পুরোনো খবর খুঁজে পাওয়া যাবে না; bodyText/autoSummary-তে খোঁজে না; প্রতি keystroke-এ সব কার্ড rebuild (ছবি চালু থাকলে আবার load); query পাতা ছাড়লেও থেকে যায়; clear (×) বোতাম ফাঁকা অবস্থাতেও থাকে; keyboard auto-focus নেই।
- **ঠিক:** `/api/search` ব্যবহার, debounce, ফাঁকা অবস্থায় সাম্প্রতিক/জনপ্রিয় শব্দ।

### ১৮. সর্বশেষ/বিভাগ পাতায় শূন্য-খবরের chip ও ভুল সংখ্যা
- **কোথায়:** `MainActivity.kt:1514` latestView, `1544` catsView
- **প্রমাণ:** সব ১৫ বিভাগ ও সব enabled পত্রিকার chip — trade-customs, রাইজিংবিডি, আমদানি রপ্তানি বাছলেই খালি পাতা। বিভাগ কার্ডের সংখ্যা home-উপসেটের (জাতীয় ১৯ বনাম আসল ১৪৬)। জেলা chip চাপলে খবর নয়, follow toggle — নির্দেশ লেখা থাকলেও প্রত্যাশার উল্টো।
- **ঠিক:** count backend থেকে; শূন্য হলে chip-এ নির্দেশ; জেলা চাপলে জেলার পাতা, follow আলাদা বোতামে।

### ১৯. Article পাতায় একই summary দুবার; sitemap খবরে প্রায় কিছুই নেই
- **কোথায়:** `MainActivity.kt:2038` articleView, `1872` autoSummaryCard
- **প্রমাণ:** বাইরের খবরে "এক নজরে" আর "পত্রিকার সংক্ষেপ" প্রায় একই লেখা। Live home-এর ৪৯ খবরের ২০টিতে autoSummary খালি, ১৬টিতে summary নেই (যুগান্তর/TBS sitemap) — পাতায় শুধু headline + বোতাম। ছবির caption/credit দেখানো হয় না। "পড়ার সেটিংস" শুধু own খবরে।
- **ঠিক:** summary থাকলে একটাই ব্লক; খালি হলে সৎ নির্দেশসহ সরাসরি মূল খবরের বোতাম বড় করে।

### ২০. অভিযোগ বোতাম মৃতপ্রায় — প্রাপকহীন mailto
- **কোথায়:** `MainActivity.kt:2137` (`mailto:?subject=...`), About পাতার takedown প্রতিশ্রুতি
- **প্রমাণ:** কোনো email ঠিকানা নেই; mail app খুললেও কাকে পাঠাবে বোঝা যায় না। প্রকাশকের takedown পথ হিসেবে অকার্যকর।
- **ঠিক:** আসল যোগাযোগের ঠিকানা/ফর্ম; About-এও উল্লেখ।

### ২১. Follow + Block একসঙ্গে চালু থাকে
- **কোথায়:** `MainActivity.kt:1942` listPage source, `2261` sourcesManageView
- **প্রমাণ:** একই পত্রিকা follow ও block দুটোই হতে পারে; block জেতে কিন্তু profile-এ follow সংখ্যায় গোনা হয়, অবস্থা লেখা বিভ্রান্তিকর।
- **ঠিক:** একটা চালু করলে অন্যটা বন্ধ।

### ২২. বন্ধ source অদৃশ্য; মৃত source স্বাভাবিক দেখায়
- **কোথায়:** `MainActivity.kt:2261` (শুধু enabled), live `/api/sources`
- **প্রমাণ:** সমকাল/ইত্তেফাক/বাংলানিউজ২৪ অ্যাপে কোথাও নেই — ব্যবহারকারী জানেই না কেন নেই। রাইজিংবিডি 403-এ মৃত, আমদানি রপ্তানিতে ০ খবর — তবু follow তালিকায় স্বাভাবিক। Health তথ্য অ্যাপে দেখানো হয় না।
- **ঠিক:** "শীঘ্রই আসছে/এখন পাওয়া যাচ্ছে না" অবস্থাসহ সব source; health অনুযায়ী নির্দেশ।

### ২৩. Keyword block: এক অক্ষরেই সব খবর উধাও হতে পারে
- **কোথায়:** `MainActivity.kt:2303`, `Data.kt:113-120`
- **প্রমাণ:** "ক" জাতীয় ছোট শব্দ block করলে প্রায় সব খবর লুকিয়ে যাবে, সতর্কতা/কয়টি খবর আটকাবে তার preview নেই। মিল শুধু title+summary-তে (source/বিভাগ/body নয়)।
- **ঠিক:** ন্যূনতম দৈর্ঘ্য/সতর্কতা, প্রভাবের সংখ্যা দেখানো।

### ২৪. Login যাচাই আংশিক; Firebase UID অব্যবহৃত; logout-এ তথ্য থেকে যায়
- **কোথায়:** `Auth.kt:45-90` (idToken খালি বা নেট ব্যর্থ হলে স্থানীয় login মেনে নেওয়া), `MainActivity.kt:1226,1755`
- **প্রমাণ:** যাচাই ছাড়াই নাম/email বসতে পারে; "UID পরে sync হবে" মন্তব্য থাকলেও sync কোড নেই; firebaseUid কোথাও ব্যবহার হয় না। Logout-এ follow/bookmark/history থেকে যায় (shared ফোনে privacy), নিশ্চিতকরণ নেই, signOut async শেষ হওয়ার আগেই UI বদলে যায়। Login বোতামে double-tap সুরক্ষা নেই।
- **ঠিক:** যাচাই ব্যর্থ হলে সৎ বার্তা; logout-এ পছন্দ মোছার বিকল্প।

### ২৫. App update: mandatory হলেও বন্ধ করা যায়; download বাতিল ফাঁক
- **কোথায়:** `MainActivity.kt:246-363`, `437` showSheet (scrim/back-এ বন্ধ)
- **প্রমাণ:** mandatory dialog scrim/back চেপে সরানো যায়। Download sheet বন্ধ করলে download চলতেই থাকে, শেষে হঠাৎ install dialog আসে। promptedUpdateCode dialog দেখানোর আগেই বসে — একবার মিস হলে আর মনে করায় না। APK-র checksum যাচাই নেই (Android signature-ই ভরসা)। Live manifest 1.2.1/code 4, কোড 1.3.0/code 5 — প্রকাশের পর manifest না বদলালে ব্যবহারকারী update পাবে না।
- **ঠিক:** mandatory-তে বন্ধের পথ নয়; sheet বন্ধ = download বাতিল বা চলমান নির্দেশ।

### ২৬. Refresh/অফলাইন নির্দেশ বিভ্রান্তিকর
- **কোথায়:** `MainActivity.kt:104-240`, `Api.kt:34-78`
- **প্রমাণ:** চালুর পর প্রথম fetch শেষ না হওয়া পর্যন্ত cache টাটকা হলেও "অফলাইন তথ্য" লেখা থাকে; ধীর নেটে (screenshot-এ 2.5KB/s) home gzip ~১৭KB আসতে অনেক সেকেন্ড, timeout ২০+৩০s × retry — ততক্ষণ ভুল নির্দেশ। Manual refresh চলমান থাকলে চাপ নীরবে উপেক্ষিত। Auto-refresh timer প্রতিবার onResume-তে reset — ঘন ঘন app খুললে কখনোই auto হবে না। "সর্বশেষ হালনাগাদ" সময় fetch-এর সময়, খবরের generatedAt নয়।
- **ঠিক:** অবস্থা তিন ভাগে (হালনাগাদ হচ্ছে/সর্বশেষ সফল/অফলাইন), ETag conditional request।

### ২৭. ছবি load: পুরো ফাইল memory-তে, disk cache নেই
- **কোথায়:** `MainActivity.kt:887-962` loadImage
- **প্রমাণ:** `readBytes()` দিয়ে পুরো ছবি (MB হতে পারে) memory-তে তুলে তারপর sample — কম RAM ফোনে ঝুঁকি; আকারের সীমা নেই; disk cache নেই বলে render হলেই (scroll লাফের সঙ্গে) আবার download হতে পারে (memory cache মাত্র ২৪)। http ছবি cleartext বন্ধ থাকায় নীরবে ব্যর্থ, placeholder থাকে। ছবিতে contentDescription নেই।
- **ঠিক:** stream decode + আকার সীমা + disk cache।

### ২৮. In-app browser-এর ফাঁক
- **কোথায়:** `MainActivity.kt:2396-2523`
- **প্রমাণ:** `target=_blank`/window.open মৃত (multiple windows নেই); PDF/download link-এ কিছু হয় না; HTTP error (404/403) পাতা যেমন আছে তেমনই, SSL error নীরবে আটকে যায়; address bar-এর domain navigation-এর পর হালনাগাদ হয় না; render হলেই WebView নতুন করে তৈরি হয়ে পাতা reload + পুরোনোটা destroy হয় না; `intent://` link arbitrary intent চালাতে পারে; third-party cookies চালু — About-এর privacy লেখায় উল্লেখ নেই।
- **ঠিক:** onCreateWindow/download/HTTP-SSL error handling, domain হালনাগাদ, intent সীমাবদ্ধ করা।

### ২৯. Backend: প্রতি request-এ পুরো state load; KV অব্যবহৃত
- **কোথায়:** `backend/src/worker.js:11-17`, `store.js:44-87` (৬০০ story bodyTextসহ, ৫ query), `wrangler.toml` CONFIG_KV binding কোডে কোথাও ব্যবহার নেই
- **প্রমাণ:** `/admin`, 404, app-update — সব request-এই ভারী load; ETag থাকলেও If-None-Match মানা হয় না (যাচাইয়ে 200 + পুরো body)। Free tier CPU/row-read খরচ বাড়ে।
- **ঠিক:** route অনুযায়ী হালকা query, KV/edge cache, conditional response।

### ৩০. Ingestion shard অসম; source বন্ধ/চালুতে ভাগ বদলে যায়
- **কোথায়:** `backend/src/ingest.js` currentShard/shardSources (মিনিট/১৫ % ৩)
- **প্রমাণ:** cron ০/১৫/৩০/৪৫ মিনিটে shard হয় ০,১,২,০ — shard 0 দ্বিগুণ ঘন, বাকিরা কম; enabled তালিকার ক্রম বদলালে (source on/off) কোন source কোন shard-এ তা সরে যায়। Live health-এই দেখা যায় sourceভেদে সফল সময় ১৩:০০/১৩:১৫/১৩:৩০ ছড়ানো। Feed XML পুরোটা memory-তে তুলে তারপর কাটা হয়।
- **ঠিক:** সময়-ভিত্তিক ঘূর্ণন সমান করা; source id hash দিয়ে স্থির shard।

### ৩১. বিভাগ শনাক্তকরণের substring ভুল
- **কোথায়:** `backend/src/normalize.js:51-79`
- **প্রমাণ:** word-boundary ছাড়া substring: "দল" → দলিল/দলীয়, "গান" → গান্ধী, "টাকা" থাকলেই অর্থনীতি, "বন্দর" থাকলেই trade। Raw category/path আগে মিললে title আর দেখা হয় না (সমস্যা ৬)। জেলা শনাক্তেও একই — summary-তে অন্য জেলার উল্লেখ থাকলেই সেই জেলার খবর হয়ে যায়, দীর্ঘতম নাম আগে মেলে।
- **ঠিক:** শব্দ-সীমানা/ওজনভিত্তিক scoring, dateline অগ্রাধিকার।

### ৩২. নিজের লেখার body এক অনুচ্ছেদে গলে যায়; caption মেশানো
- **কোথায়:** `backend/src/normalize.js:96-98` truncate (সব whitespace এক space), live `/api/story/:id`
- **প্রমাণ:** body শুরু হয় title + "ডানদিকের ছবি: … (ছবি: …, Wikimedia Commons…)" দিয়ে, অনুচ্ছেদ ভাগ নেই — native reader-এর `\n\n` ভাগ কখনো কাজ করবে না। Summary-তেও caption ঢুকে পড়ে (screenshot ২–৩-এ কার্ডে ছবির credit লেখা দেখা যাচ্ছে)।
- **ঠিক:** অনুচ্ছেদ সংরক্ষণ করে truncate; caption/credit আলাদা করে বাদ বা আলাদা field-এ।

### ৩৩. Cluster: শৃঙ্খল-মিলে আলাদা ঘটনা মিশতে পারে; id অস্থির
- **কোথায়:** `backend/src/normalize.js:217-271` (union-find transitive), cluster id = সদস্য তালিকার hash
- **প্রমাণ:** A~B, B~C হলে A,C আলাদা ঘটনা হলেও এক cluster। সদস্য বদলালেই cluster id বদলে যায় — খোলা তুলনা পাতা/লিংক ভেঙে যায়। তুলনা পাতার "মিল/পার্থক্য" শুধু headline শব্দ — "ছাড়াবে" বনাম "ছাড়াতে" পার্থক্য হিসেবে দেখায় (live cluster-এ প্রমাণ)।
- **ঠিক:** centroid-ভিত্তিক মিল, স্থির id (প্রথম story ভিত্তিক), শব্দের মূল রূপ মেলানো।

### ৩৪. Admin API/পাতার ফাঁক
- **কোথায়:** `backend/src/app.js:220-371`, `admin-page.js`
- **প্রমাণ:** admin পাতায় app-update প্রকাশ, AI toggle, summary regenerate-এর UI নেই (API আছে); breaking pin তুলে নেওয়ার বোতাম নেই; category mapping মোছা যায় না; push শুধু queue (FCM নেই) — পাতায় লেখা আছে, ভালো; token তুলনা constant-time নয়, rate limit নেই; CORS `*` সব route-এ। Category-mapping/summary-all-এ শত শত UPDATE এক batch-এ — D1 সীমায় আটকাতে পারে।
- **ঠিক:** admin UI সম্পূর্ণ করা, pin/mapping মোছা, rate limit।

### ৩৫. Accessibility ঘাটতি
- **কোথায়:** `Ui.kt:244-264` (icon contentDescription = ইংরেজি নাম), `586` MaterialSwitch (label/state নেই), chip উচ্চতা 40dp, বোতাম LinearLayout (role নেই), থিম বাছাই শুধু রঙে
- **প্রমাণ:** TalkBack-এ "bookmark", "switch" শুনবে, কোনটা selected বোঝা যাবে না; ছোট touch target।
- **ঠিক:** বাংলা contentDescription, selected state, অন্তত 48dp target।

### ৩৬. অবস্থা সংরক্ষণ নেই (process death)
- **কোথায়:** `MainActivity.kt:53-101,104` (stack/tab/filter সব memory-তে, savedInstanceState ব্যবহার নেই)
- **প্রমাণ:** ফোন memory চাপে app মারলে ফিরে এসে home/onboarding থেকে শুরু, পড়তে থাকা খবর/খোঁজ হারায়। Rotation configChanges দিয়ে সামলানো, কিন্তু landscape/tablet-এ পূর্ণ-প্রস্থ লম্বা লাইন, max-width নেই।
- **ঠিক:** stack ও পাতার অবস্থা save/restore; বড় পর্দায় content max-width।

---

## ছোট সমস্যা

### ৩৭. পুরোনো/ভুল লেখা
- Screenshot-এর "Backend চালু হলে জেলা অনুযায়ী খবর আসবে" — বর্তমান কোডে ঠিক হয়েছে ("এই জেলার খবর এখনো আসেনি"), কিন্তু `Api.kt:11` মন্তব্য "Backend এলে…", `worker.js:1`/`wrangler.toml:1`/`backend/README.md:5` "deploy হয়নি", config-এ 0.1.0-mvp — সব পুরোনো।
- "সম্পাদকের বাছাই" আসলে cluster+নতুনত্বের হিসাব, সম্পাদক নেই; নিচে "সবচেয়ে পড়া তালিকা… আসবে" লেখা বিভ্রান্তিকর (`MainActivity.kt:1396`)।
- অটো হালনাগাদ বন্ধ থাকলে সেটিংসে লেখা হয় "অ্যাপ খোলা থাকলে **বন্ধ পরপর** নতুন খবর দেখা হবে" (`MainActivity.kt:1846`)।
- তুমি/আপনি মিশ্রণ: "বাছাই করো/দেখতে পারো" বনাম "বাছাই করে দেখুন/লুকিয়ে রাখুন" — একই অ্যাপে দুই সম্বোধন।
- "Follow: ২ জেলা · ৩ বিষয় · ১১ পত্রিকা" (screenshot ১) — ইংরেজি Follow, login/Guest/Logout/Keyword block মিশ্র ভাষা; সিদ্ধান্ত নিয়ে একরূপ করা ভালো।
- জেলা বানান অমিল: অ্যাপে "রাঙামাটি" (`Data.kt:188`), backend-এ "রাঙ্গামাটি" (`config.js:27`) — ওই জেলা follow করলে খবর কখনো মিলবে না।

### ৩৮. মৃত/অর্ধমৃত বোতাম
- Search পাতায় ওপরের search আইকন চাপলে কিছু হয় না (`MainActivity.kt:734`)।
- Search/keyword-এর × বোতাম ফাঁকা অবস্থাতেও থাকে।
- তুলনা পাতায় sort chip আর "সাজানো" বোতাম একই কাজের দুই পথ।
- ছবি toggle-এর সারি চাপলে কিছু হয় না, শুধু switch-এ কাজ করে।
- Logo চাপলে নীরবে home (stack হারায়) — ইঙ্গিত নেই।

### ৩৯. হোম পাতার পুনরাবৃত্তি ও সাজানো
- একই খবর ব্রেকিং → সর্বশেষ → cluster → জেলা → সম্পাদকের বাছাই → নিজের বিজ্ঞাপন কার্ডে বারবার আসতে পারে (dedup আংশিক)।
- "তোমার জন্য" score-এ নতুনত্বের ক্ষয় নেই — পুরোনো followed খবর টাটকা খবরের ওপরে উঠতে পারে।
- পত্রিকা সারিতে যেসব source-এর home-খবর নেই তারা অনুপস্থিত; সংখ্যা উপসেটের।
- নিজের প্রকাশনার কার্ডে "বিজ্ঞাপন" লেবেল — নিজের লেখা হলে লেবেলের যুক্তি পরিষ্কার নয়।

### ৪০. সময়/সংখ্যা প্রদর্শন
- `Data.kt:32-41` formatTime: ভুল তারিখে কাঁচা ISO লেখা UI-তে দেখাবে; ভবিষ্যতের তারিখে সুরক্ষা নেই; "সকাল ১১:৪৭" জাতীয় প্রহর-নাম সীমান্তে অদ্ভুত লাগতে পারে (screenshot ৩)।
- আপেক্ষিক সময় ("২ ঘণ্টা আগে") নেই — সব জায়গায় পূর্ণ তারিখ।
- Font slider-এ শতাংশ পূর্ণসংখ্যায় কাটা; preset-এর সঙ্গে slider মান না মিললে কোনো preset selected দেখায় না (ঠিক আছে, কিন্তু screenshot-এ thumb অবস্থান দেখে বোঝা কঠিন)।

### ৪১. থিম/আইকন পলিশ
- System dark mode অনুসরণ করে না; default সবসময় light।
- Launcher icon adaptive নয় (শুধু vector, লাইনের ছবি — "খ" লোগোর সঙ্গে মেলে না), কিছু launcher-এ ছোট/কাটা দেখাতে পারে।
- Navigation bar রঙ (surfaceContainer) আর bottom nav পটভূমি (surface) অমিল।
- Source avatar-এর আদ্যক্ষর: "TBS বাংলা" → "T", যুক্তাক্ষর/emoji নামে take(1) ভাঙতে পারে; profile avatar-এও একই।

### ৪২. Backend ছোটখাটো
- `/api/latest` ইত্যাদিতে pagination cursor নেই (limit সর্বোচ্চ ১০০); search শুধু title+summary substring, বাংলা রূপভেদ (য়/য) মেলে না।
- পুরোনো খবর মোছার SQL তারিখ তুলনা string-ভিত্তিক (`store.js:171`) — সীমানায় একদিন এদিক-ওদিক।
- Health-এ disabled source-এর health null; amdaniroptani ০ item হলেও ok=true।
- Summary: বাইরের খবরে প্রায় সবই limited=true (live latest ১০০/১০০) — "সীমিত তথ্যের ভিত্তিতে" chip প্রায় সব কার্ডে, অর্থ হারায়।
- `USER_AGENT`-এ ব্যক্তিগত email প্রকাশ্যে; bot পরিচয় 0.1 সংস্করণে আটকে।
- Seed (২৩২ খবর, ২৯ ডিসেম্বর সকালের) APK-তে বান্ডল — প্রথম চালুতে নেট না থাকলে পুরোনো খবর "অফলাইন তথ্য" হিসেবে, তারিখের নির্দেশ ছাড়া।

### ৪৩. Privacy/About অসম্পূর্ণ
- About-এ WebView third-party cookies, ছবি চালু থাকলে প্রকাশকের সার্ভারে request, Google/Firebase, API সার্ভার, GitHub থেকে update download — এসবের উল্লেখ নেই। `allowBackup` default চালু — prefs (email, bookmark) backup-এ যেতে পারে।

---

## যা ঠিক আছে (সংক্ষেপে)

- **কাঠামো:** native Kotlin Views, কোনো ভারী dependency নয়; token-ভিত্তিক Light/Dark/Sepia একই নামে; Bornomala পুরো অ্যাপে, fallbackসহ; system animation বন্ধ থাকলে animation বন্ধ।
- **নিয়ম মানা:** বাইরের খবরে headline+summary+source+link, পুরো লেখা in-app browser-এ অপরিবর্তিত; summary সীমা ২৮০ অক্ষর; sitemap খবরে বানানো summary নয়, limited চিহ্ন; AI summary toggle default off, সংখ্যা-যাচাইসহ fallback।
- **Backend:** admin token ছাড়া 401, takedown/source off/pin/mapping/app-update API, manifest যাচাই (https বাধ্যতামূলক), health রেকর্ড, cluster-এ তারিখ-শব্দ বাদ দেওয়ার যত্ন, dedupe, Dhaka সময় রূপান্তর, gzip।
- **অ্যাপ:** guest mode পুরো চলে; ছবি default বন্ধ (ডেটা সাশ্রয়) ও পছন্দ মনে থাকে; pull-to-refresh, auto-refresh বিরতি, নতুন খবরের pill, skeleton; back navigation-এ sheet/drawer/browser history ক্রম ঠিক; WebView-তে file/content access বন্ধ, mixed content বন্ধ; APK provider শুধু updates ফোল্ডারের .apk দেয়; update download-এ progress/বাতিল/অনুমতি পথ আছে।
- **Live অবস্থা:** API চালু, cron ingestion চলছে (১৩:৩০ সফল), ৮টি enabled source-এর ৭টি সফল, configVersion sync কাজ করে।

## অগ্রাধিকার অনুযায়ী ঠিকের ক্রম (প্রস্তাব)

1. Admin XSS escape (৪) — নিরাপত্তা, ছোট কাজ।
2. Own খবরের body `/api/story/:id` থেকে (১) + সংরক্ষিত snapshot (৩)।
3. সর্বশেষ/বিভাগ/জেলা/search আসল route-এ (২, ৫, ১৭, ১৮) + সংখ্যা ঠিক করা।
4. trade-customs slug + বিভাগ scoring (৬, ৩১), রাঙ্গামাটি বানান (৩৭)।
5. Scroll অবস্থান ধরে রাখা (৭), glass/snackbar/pull indicator (১০–১২)।
6. ব্রেকিং pin (৮), follow/block একচেটিয়া (২১), অভিযোগের ঠিকানা (২০)।
7. README/version/test হালনাগাদ (৯)।

---

## ঠিকের অবস্থা (v1.3.0 build-এ)

**ঠিক হয়েছে:** ১ (own body /api/story থেকে), ২ (সর্বশেষ/search/list-এ বাড়তি খবর route থেকে), ৩ (সংরক্ষিত/ইতিহাস snapshot), ৪ (admin XSS), ৫ (উপজেলা অভিধান ৩৯৬ + URL জেলা), ৬+৩১ (trade-customs + বিভাগ scoring), ৭ (scroll অবস্থান), ৮ (breaking pin), ৯ (README/version/test), ১০ (top bar অস্বচ্ছ), ১৬ (drawer অনুমান জেলা নয়), ১৭ (backend search), ২০ (অভিযোগের ঠিকানা), ২১ (follow/block একচেটিয়া), ২৩ (keyword ন্যূনতম ৩ অক্ষর), ২৯ (ETag 304 + হালকা route), ৩০ (shard সমান), ৩২ (অনুচ্ছেদ/caption), ৩৪ আংশিক (pin/mapping মোছা, constant-time token), ৩৭ আংশিক (রাঙ্গামাটি বানান, পুরোনো লেখা), cluster সব source (১১/১১), সামারি বহু-বাক্য।

**বাকি (পরের সংস্করণে):** ১১ snackbar swipe, ১২ pull indicator অবস্থান, ১৩ বড় ফন্ট layout, ১৪ edge-to-edge insets, ১৫ onboarding skip/back, ১৮ বিভাগ সংখ্যা backend count থেকে, ২২ মৃত source নির্দেশ, ২৪ login যাচাই কড়া, ২৫ mandatory update বন্ধ-রোধ, ২৭ ছবি disk cache, ২৮ in-app browser ফাঁক, ৩৩ cluster স্থির id, ৩৪ বাকি (rate limit/CORS/admin UI), ৩৫ accessibility, ৩৬ process death, ৪১–৪৩ পলিশ/privacy। কারণ: v1.3.0-তে মূল ফিচার-ভাঙা সমস্যাগুলো আগে; এগুলো ব্যবহার-কষ্ট/পলিশ পর্যায়ের, ফোন যাচাইয়ের পর অগ্রাধিকার ঠিক হবে।

---

## পূর্ণ audit সমাপ্তি (v1.4.0, ২৯ ডিসেম্বর ২০২৬ বিকেল)

Easin বলেছেন পূর্ণ audit হয়নি — ঠিক। v1.3.0-তে মাঝারি/ছোট বাকি ছিল। v1.4.0-তে বাকি সব + নতুন পূর্ণ audit (কোড + live API + প্রতিটি পাতা/বোতাম) + UX audit। Backend test 63/63, Android test 18/18, build সফল, APK 3,175,324 byte, v1.4.0/code 6। **Deploy/release হয়নি** — backend ঠিকগুলো deploy-এর পর live হবে; live API এখনো v1.3.0 code (যাচাই: config/home/latest/sources/app-update 200, search q ছাড়া 400, ভুল route 404, ingestion ১৪:৪৫ সফল)।

### ৪৩টির অবস্থা
- **v1.3.0-তেই ঠিক:** ১–১০, ১৬, ১৭, ২০, ২১, ২৩, ২৯–৩২ (বিস্তারিত ওপরে)।
- **v1.4.0-তে ঠিক:** ১১ snackbar swipe/close/undo/অবস্থান; ১২ pull indicator দৃশ্যমান, আড়াআড়ি gesture আলাদা; ১৩ বড় ফন্টে bar মাপা padding, label ellipsis, chip wrap; ১৪ edge-to-edge insets + থিম অনুযায়ী window/nav রঙ; ১৫ onboarding skip/back/search/sticky বোতাম; ১৮ বিভাগ সংখ্যা backend count, শূন্য chip নির্দেশ, জেলা chip=পাতা; ১৯ summary দ্বিগুণ বাদ, খালি হলে সৎ নির্দেশ+বড় বোতাম, caption; ২২ বন্ধ/মৃত source অবস্থাসহ সব তালিকায় (backend health home/config/sources-এ); ২৪ login যাচাই কড়া (যাচাই ব্যর্থ=login নয়), double-tap রোধ, logout-এ তথ্য মোছার বিকল্প; ২৫ mandatory sheet বন্ধ হয় না, download বাতিল, APK https/আকার/ZIP যাচাই; ২৬ refresh তিন অবস্থা + ETag 304; ২৭ ছবি stream decode + disk cache 24MB + আকার সীমা; ২৮ browser: window.open একই WebView, download, HTTP/SSL বাংলা error পাতা, domain হালনাগাদ, intent সীমা, third-party cookies বন্ধ; ৩৩ cluster স্থির id + centroid (chain মেশে না) + stemmer; ৩৪ admin UI সম্পূর্ণ (app-update/AI toggle/summary regenerate/pin-mapping মোছা), rate limit, admin CORS বন্ধ; ৩৫ accessibility বাংলা label/48dp/selected; ৩৬ process death অবস্থা ফেরত + বড় পর্দা max-width 720dp; ৩৭ লেখা একরূপ (আপনি, অনুসরণ/অতিথি/প্রবেশ); ৩৮ মৃত বোতাম সব; ৩৯ হোম dedup পূর্ণ + নতুনত্ব ক্ষয়; ৪০ আপেক্ষিক সময় + তারিখ সুরক্ষা; ৪১ system dark option/default, adaptive icon, nav রঙ মিল, avatar আদ্যক্ষর; ৪২ pagination cursor, search রূপভেদ, পুরোনো মোছা সঠিক, health সৎ, limited chip অর্থবহ, UA-তে email বাদ, seed তারিখ field; ৪৩ privacy পূর্ণ, allowBackup=false।
- **সৎ সীমা (অসম্ভব/সিদ্ধান্ত):** cluster anchor story মুছলে id বদলাতে পারে (স্থায়ী registry ছাড়া নয়); একই ছাঁচের আলাদা ঘটনা heuristic-এ কখনো মিশতে পারে; admin rate limit isolate-memory (কঠোর রূপে Cloudflare dashboard rule লাগবে); preview sheet PNG নতুন হয়নি (VM-এ headless browser নেই, HTML হালনাগাদ); ফোনে যাচাই বাকি (browser আচরণ, process death, TalkBack, বড় ফন্ট, icon, login)।

### নতুন audit-এ পাওয়া বাড়তি সমস্যা (সব ঠিক)
Android: /api/story wrapper parser খুলত না (own body আসতই না — ১ অর্ধেক ছিল), ভাঙা JSON element-এ পুরো feed বাদ যেত, 404-এ অকারণ retry, উত্তরে আকার সীমা ছিল না, sheet ছোট পর্দায় আটকাত, খোঁজে প্রতি অক্ষরে সার্ভার ডাক, শব্দ বন্ধে প্রভাব preview ছিল না।
Backend: য় precomposed রূপে stemmer/জেলা ভাঙত (আলাদা আগুন এক cluster), তারিখহীন খবর মাথায় উঠত, ভবিষ্যৎ তারিখ clamp ছিল না, http ছবি, admin validation ফাঁক (খালি body-তে source বন্ধ), body আকার সীমা, push queue সীমা, public config-এ অভ্যন্তরীণ mapping ফাঁস, takedown anchor-এর শিরোনাম থেকে যেত, summary-all CPU ঝুঁকি, feed XML পুরো memory, mapping substring ভুল, ভাঙা JSON-এ API ভাঙত, অব্যবহৃত KV binding।

### UX audit
Tap-সংখ্যা: onboarding এড়িয়ে হোমে ৩ ধাপ→১ tap; জেলা বাছাই শেষ sticky বোতামে ১ tap; খোঁজা শুরু ২→১ tap; সংরক্ষণে undo; জেলার খবর chip-এ ১ tap (অনুসরণ ইচ্ছাকৃত ২ tap, প্রত্যাশা মেলে); ছবি toggle সারির যেকোনো জায়গায়; থিম ২ tap; সেটিংস ১ tap।
পর্যবেক্ষণ/সমাধান: onboarding-এ পালানোর পথ ও sticky নিচের bar (এক হাতে বুড়ো আঙুল), ৬৪ জেলায় search; ধীর নেটে অবস্থা তিন ভাগে স্পষ্ট + ETag-এ ডেটা সাশ্রয় + snackbar swipe; ছোট পর্দায় drawer ৮৫%/sheet scroll/chip wrap; সব target ≥48dp; পাঠযোগ্যতা line-height ১.৫৫–১.৬৮, ছোট লেখা বড়, contrast token ঠিক, আপেক্ষিক সময়; বিভ্রান্তিকর লেখা একরূপ, শূন্য/মৃত অবস্থায় চাপের আগেই নির্দেশ; login ব্যর্থ হলেও অতিথি হিসেবে পড়া যায় বলে error-এ লেখা।
বাকি ঝুঁকি: ফোনে বড় ফন্ট/TalkBack/edge-to-edge যাচাই; download notification-এ Android 13+ অনুমতি লাগতে পারে (ফাইল নামবে, snackbar জানাবে)।
