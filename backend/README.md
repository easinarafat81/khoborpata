# খবরপাতা Backend (v1.4.0)

অল-ইন-ওয়ান বাংলা নিউজ অ্যাপের backend: RSS/Atom + Google News sitemap ingestion,
normalize, duplicate বাদ, একই ঘটনার cluster, JSON API, admin panel।
**Deploy live** (২৯ ডিসেম্বর ২০২৬ থেকে): Cloudflare Worker `khoborpata-api`
(nsdnirob.93 অ্যাকাউন্ট, workers.dev ঠিকানা `khoborpata-api.nsdnirob-93.workers.dev`),
D1 `khoborpata-db`, ১৫ মিনিটের cron ingestion চলছে। অ্যাপের শেষ প্রকাশিত
সংস্করণ v1.3.0 / versionCode 5; live update manifest-এ আগের প্রকাশিত
1.2.1 / code 4 আছে (নতুন APK প্রকাশে admin API দিয়ে বদলাতে হবে)।
Backend code v1.4.0 (audit #৩৩/#৩৪/#৪২ + পূর্ণ audit-এর ঠিক) — **এই
বদলগুলো এখনো deploy হয়নি**, deploy না করা পর্যন্ত live-এ আগের code-ই
চলছে। বাইরের dependency নেই (Node 18+ / Cloudflare Workers)।

## সিদ্ধান্ত ও সীমানা (Easin, ২৯ ডিসেম্বর ২০২৬)

- Deploy **nsdnirob.93** অ্যাকাউন্টে (Cloudflare ও Firebase দুটোই), ফ্রি serverless:
  Cloudflare Workers + D1 + cron (KV namespace তৈরি আছে, binding অব্যবহৃত বলে সরানো); Firebase Spark (Google login চালু; FCM/user sync পরে)।
- ওই Cloudflare account-এর আগের **Patrika Pro license Worker (`patrika-pro-license`) ও অন্য Worker
  একদম ছোঁয়া যাবে না**। খবরপাতার আলাদা Worker **`khoborpata-api`**,
  আলাদা D1 database **`khoborpata-db`**, আলাদা KV namespace — সব তৈরি ও live।
- Firebase-এ আগের **dorkarpata-forum** project-এ মেশানো হয়নি — খবরপাতার
  আলাদা project আছে (Google sign-in চালু)।
- **নতুন deploy-এ Easin-এর অনুমতি লাগবে**; sign-in লাগলে তাঁর উপস্থিতি ছাড়া করা যাবে না।
- Copyright নিয়ম: বাইরের খবর শুধু headline + ছোট summary (≤২৮০ অক্ষর) + source + মূল লিংক।
  Feed-এ পুরো লেখা এলেও সংরক্ষণ/পরিবেশন হয় না (`bodyText` সবসময় null)।
  নিজের ৩ সাইটের লেখা পুরো (native reader)। BBC/DW licence ঝুঁকিতে বাদ।

## Local চালানো

```bash
node scripts/ingest.mjs     # আসল feed থেকে ingestion -> seed.json
node dev/server.js          # seed.json থেকে API: http://localhost:8787/api/home
node dev/server.js --ingest # টাটকা ingestion করে API
ADMIN_TOKEN=local-test node dev/server.js   # admin চালুসহ: /admin
node --test test/*.test.js  # unit test
```

## API

| Route | কাজ |
|---|---|
| `GET /api/config` | configVersion, ১৫ বিভাগ (**countসহ**), ৬৪ জেলা, source তালিকা (**health.status + storyCountসহ**, বন্ধগুলোসহ), breaking pin, **সর্বশেষ ingestion সময়, dataAsOf/seedGeneratedAt, appUpdate manifest** |
| `GET /api/app-update` | app update manifest `{versionCode, versionName, apkUrl, notes, mandatory}` + configVersion; `apkUrl: null` = update নেই |
| `GET /api/home` | অ্যাপের Feed schema (generatedAt/**dataAsOf/seedGeneratedAt**/sources **health+storyCountসহ**/stories/clusters, slim story, breakingId + **breakingPinned**, categories **countসহ**) — ধীর নেটের জন্য হালকা |
| `GET /api/latest?limit=&source=&district=&category=&before=&offset=` | সময় অনুযায়ী খবর; filter একসঙ্গে চলে; limit সর্বোচ্চ ১০০; **pagination cursor** (`before=<nextCursor>`, offset-ও চলে), response-এ `total/limit/offset/hasMore/nextCursor`। district একরূপ বানানে (রাঙ্গামাটি); অজানা source/category 404 |
| `GET /api/categories/:id?limit=&before=&offset=` | বিভাগের খবর + pagination (id: national, politics, economy, trade-customs, international, district, sports, entertainment, technology, education, jobs, health, religion, history-feature, video) |
| `GET /api/story/:id` | খবরের detail; নিজের হলে পুরো `bodyText`, বাইরের হলে null + মূল লিংক; একই ঘটনার অন্য source |
| `GET /api/cluster/:id` | তুলনা: প্রতিটি পত্রিকার headline/summary/সময়/মূল লিংক, timeline (প্রথম থেকে কত মিনিট পরে), মিলের শব্দ (`commonWords`), প্রতিটির আলাদা শব্দ (`uniqueWords`) |
| `GET /api/sources` | সব source (বন্ধসহ) + `health {ok,status,itemCount,lastSuccessAt,lastAttemptAt,error}` (status: ok/error/empty/stale/disabled/url-todo/never-run; health কখনো null নয়) + `storyCount` |
| `GET /api/search?q=&limit=&before=&offset=` | headline/summary/autoSummary/source/জেলায় খোঁজা, **বাংলা রূপভেদ fold** (য়/য, ং/ঙ, ড়/ড, ণ/ন, ী/ি, অঙ্ক — দুই দিকেই), একাধিক শব্দে AND, paginationসহ |
| `GET /admin` | static admin পাতা |
| `GET/POST/DELETE /api/admin/*` | token-protected (`Authorization: Bearer <ADMIN_TOKEN>`, constant-time তুলনা): source on/off, ব্রেকিং pin (`DELETE /api/admin/breaking`-এ pin মোছা), takedown, বিভাগ mapping (`DELETE /api/admin/category-mapping` `{raw}`-এ mapping মোছা + recategorize), push queue, **AI সামারি toggle + সামারি regenerate, app-update manifest** (`POST /api/admin/app-update`)। **প্রতিটি বদলে configVersion বাড়ে** |

Public GET route-গুলোতে `ETag` থাকে; `If-None-Match` মিললে `304` (body নেই)।
`HEAD` = GET-এর header, body ছাড়া। `/admin` পাতা ও অজানা route-এর
404-এ D1 state load হয় না। Admin পাতায় feed-এর মান `textContent`
দিয়ে বসে (XSS নয়) আর token শুধু পাতার memory-তে থাকে
(sessionStorage-এ নয়)। Admin UI সম্পূর্ণ: source on/off, mapping
বসানো/মোছা, ব্রেকিং pin বসানো/তোলা, takedown, push queue,
**app-update প্রকাশ/বন্ধ ফর্ম, AI toggle, সামারি regenerate
(খবর/cluster/সব)**।

**CORS:** public API শুধু পড়ার ও credential-হীন বলে public GET-এ
`access-control-allow-origin: *` রাখা হয়েছে (সংবেদনশীল তথ্য নেই,
ওয়েব থেকে পড়া আটকানোর কারণ নেই)। Admin route-এ CORS নেই —
cross-origin browser admin response পড়তে পারে না, preflight 403।

**Admin rate limit:** IP-ভিত্তিক in-memory — ৫ মিনিটে ১০টি ভুল token
বা ৬০০ admin request ছাড়ালে `429` + `retry-after`। সৎ সীমা: প্রতি
Worker isolate-এর memory, isolate বদলালে হিসাব শূন্য; অনেক IP-র
আক্রমণ এতে আটকায় না (KV eventual consistency + লেখার quota-য় আরও
দুর্বল হতো)। আসল সুরক্ষা শক্ত `ADMIN_TOKEN` + constant-time তুলনা;
কঠোর সীমা চাইলে Cloudflare dashboard-এ `/api/admin/*`-এ Rate
Limiting rule বসাতে হবে।

## App update manifest ও config sync

`GET /api/app-update` অ্যাপের version-check manifest দেয়:

```json
{ "versionCode": 5, "versionName": "1.3.0", "apkUrl": null,
  "notes": "", "mandatory": false, "configVersion": 1 }
```

- **অ্যাপের নিয়ম:** ইনস্টল করা `versionCode` manifest-এর চেয়ে কম **এবং**
  `apkUrl` non-null হলেই update দেখাবে (`mandatory: true` হলে জোর করে)।
  `apkUrl: null` হলে version যাই হোক, update নেই।
- **Default সৎ অবস্থা:** অ্যাপের বর্তমান সংস্করণ v1.3.0 / versionCode 5,
  তাই default manifest-ও 5 / "1.3.0", কিন্তু `apkUrl: null` — D1 meta
  হারালেও বানানো update prompt যাবে না। উপরের উদাহরণ code-এর default
  (D1 meta-তে manifest না থাকলে এটাই যায়); live manifest admin API দিয়ে
  বসানো, ২৯ ডিসেম্বর ২০২৬-এ live-এ 1.2.1 / code 4 ছিল। নতুন APK
  প্রকাশে manifest-এ **আসল** নতুন versionCode/versionName + https apkUrl
  বসাতে হবে।
- **configVersion-এর সঙ্গে সম্পর্ক:** admin manifest বদলালেই অন্য admin বদলের
  মতোই `configVersion` এক বাড়ে ও D1 `meta`-র `app_update` (JSON) সারিতে
  সংরক্ষিত হয়। তাই `/api/config` poll করা অ্যাপ version বদল টের পেয়ে
  `/api/app-update` আবার দেখলেই নতুন manifest পায় (manifest `/api/config`-এর
  `appUpdate` field-এও থাকে)। দুই route-এই `cache-control: max-age=60` —
  বদল পৌঁছাতে সর্বোচ্চ ~১ মিনিট দেরি হতে পারে।

### Config sync / auto-refresh তথ্য (`GET /api/config`)

- `configVersion` — শুধু **admin বদলে** বাড়ে (source/pin/mapping/manifest ইত্যাদি);
  ingestion-এ বাড়ে না। বদল দেখলে অ্যাপ config আবার টানবে।
- `lastIngestionAt` — সব source-এর health থেকে সর্বশেষ **সফল** ingestion সময়
  (Asia/Dhaka ISO); এখনো ingestion না হলে `null`। `lastIngestionAttemptAt` —
  সর্বশেষ চেষ্টার সময় (ব্যর্থসহ)। খবর কতটা টাটকা/auto-refresh দরকার কিনা,
  অ্যাপ এটা দেখে বুঝবে; cron ingestion চললে এই সময় নিজে এগোয়।
- `generatedAt`, `appUpdate` (উপরে), বিভাগ/জেলা/source তালিকা আগের মতোই।

### নতুন APK প্রকাশের ধাপ

1. Android-এ `versionCode` আগের চেয়ে বাড়িয়ে (যেমন 5 → 6) ও `versionName`
   মিলিয়ে (যেমন `"1.4.0"`) **একই signing key** দিয়ে signed APK বানানো —
   key বদলালে পুরোনো ইনস্টলের ওপর update বসবে না।
2. APK এমন https জায়গায় রাখা যেখান থেকে login ছাড়া সরাসরি নামানো যায়
   (যেমন GitHub Release asset, Cloudflare R2 public bucket, নিজের hosting)।
   **Hosting এখনো বেছে নেওয়া হয়নি; Worker নিজে APK রাখে/পরিবেশন করে না** —
   manifest শুধু লিংক দেয়। লিংক ব্রাউজারে নামিয়ে যাচাই করা।
3. Admin API দিয়ে manifest প্রকাশ (token secret; partial পাঠালেও চলে —
   দেওয়া field-ই বদলায়):

   ```bash
   curl -X POST https://khoborpata-api.nsdnirob-93.workers.dev/api/admin/app-update \
     -H "Authorization: Bearer <ADMIN_TOKEN>" \
     -H "Content-Type: application/json" \
     -d '{"versionCode":6,"versionName":"1.4.0","apkUrl":"https://…/khoborpata-1.4.0.apk","notes":"কী নতুন","mandatory":false}'
   ```

   যাচাই: `versionCode` ধনাত্মক পূর্ণসংখ্যা, `apkUrl` https হতে হবে
   (http বাতিল), `mandatory: true` হলে `apkUrl` থাকতেই হবে। ভুল হলে
   400 ও কিছুই বদলায় না।
4. `GET /api/app-update` ও `/api/config` খুলে নতুন manifest + বেড়ে যাওয়া
   `configVersion` যাচাই করা। এরপর পুরোনো version-এর অ্যাপ config sync-এ
   বদল টের পেয়ে update দেখাবে; নতুন version-এর অ্যাপে দেখাবে না।
5. **Update বন্ধ/rollback:** `{"apkUrl": null, "mandatory": false}` একসঙ্গে
   পাঠালে prompt বন্ধ (versionCode থেকে গেলেও `apkUrl` null বলে update নেই)।
   `mandatory: true` শুধু সত্যিকারের জরুরি বদলে — ভুল manifest-এ অ্যাপ আটকে যেতে পারে।

**Live অবস্থা:** Worker, D1 schema, `ADMIN_TOKEN` secret ও cron ingestion
সব চালু; `/api/config`-এর `lastIngestionAt` cron-এর সফল shard অনুযায়ী
এগোয়। D1-তে `app_update` সারি না থাকলে code default manifest ব্যবহার
করে; প্রথম admin বদলেই সারি তৈরি হয় (schema আবার চালানোও নিরাপদ,
`INSERT OR IGNORE`)। Local পরীক্ষা: `ADMIN_TOKEN=local-test node dev/server.js`।

## Auto summary ("এক নজরে") — প্রতিটি খবরে

প্রতিটি story ও cluster-এ `autoSummary` field থাকে (API-র সব route ও `seed.json`-এ):

```json
"autoSummary": { "text": "২-৩ বাক্যের সামারি", "bullets": ["মূল পয়েন্ট", "..."],
                 "limited": false, "method": "extractive" }
```

- **পদ্ধতি (default): extractive Bangla sentence-scoring** (`src/summary.js`) — বাক্য ভাগ
  (দাঁড়ি/?/!; দশমিক ২.৫ ও সংক্ষেপ ড./মো. ভাঙে না), শব্দ-ঘনত্ব + অবস্থান (lead) +
  headline-শব্দ মিল + সংখ্যা/তারিখ/টাকা/নাম থাকলে ওজন, MMR দিয়ে বৈচিত্র্য।
  headline-এর পুনরাবৃত্তি, duplicate বাক্য, caption/credit ("ছবি:", Wikimedia),
  "আরও পড়ুন", কাটা বাক্য (… দিয়ে শেষ) বাদ। মূল বাক্যই বেছে নেওয়া হয়, নতুন বাক্য
  বানানো হয় না — সংখ্যা/নাম/তারিখ হুবহু থাকে।
- **নিজের ৩ সাইট** (দরকারপাতা/প্রত্নালাপ/আমদানি রপ্তানি): পুরো `bodyText` থেকে।
- **বাইরের পত্রিকা:** শুধু feed-এর summary/description যতটা এসেছে তা থেকে
  (description না থাকলে আগের ≤২৮০ অক্ষরের `summary`-ই ইনপুট)। পুরো লেখা
  scrape করে বা feed-এর `content:encoded` পুরো body থেকে সামারি বানানো হয় না।
- **তথ্য সত্যিই কম হলে** (মোট বাছা বাক্য ৩-এর কম, খালি, বা শুধু কাটা
  excerpt): `limited: true` — অ্যাপে "সীমিত তথ্যের ভিত্তিতে" chip-এর জন্য।
  ৩+ বাক্যের পূর্ণাঙ্গ সামারিতে chip নয় (আগে ৫ বাক্যের কম হলেই chip
  আসত বলে প্রায় সব কার্ডেই থাকত, অর্থ হারাত — audit #৪২)।
  sitemap/ঢাকা পোস্টের মতো headline-only খবরে `text: ""`, `bullets: []`, `limited: true`
  (বানানো তথ্য নয়)। শুধু কাটা excerpt বাক্য থাকলে সেটাই `…`সহ limited সামারি হয়।
- **Cluster যৌথ সামারি:** সব পত্রিকার summary/autoSummary মিলিয়ে; একাধিক পত্রিকায়
  মেলা শব্দের বাক্য (মিলের পয়েন্ট) বেশি ওজন পায়, duplicate বাদ। বেশিরভাগ সদস্য
  headline-only হলে `limited: true`।
- **Cache:** D1 `stories.auto_summary` (JSON) + `summary_hash` (title+summary/body-র
  hash), `clusters.auto_summary`। Cron ingestion-এ hash মিললে আগের সামারিই থাকে,
  খবর update হলে (hash বদলালে) আবার তৈরি হয়।
- **Admin:** `POST /api/admin/summary/regenerate` `{storyId}` / `{clusterId}` / `{all:true}`
  (token-protected; D1-তে সংরক্ষিত summary/body থেকে আবার তৈরি — বাইরের খবরে তাই
  ingestion-এর description-ভিত্তিক সামারির চেয়ে কিছুটা ছোট হতে পারে)।
  `POST /api/admin/ai-summary` `{enabled: true|false}` — Workers AI toggle।

### Workers AI ঐচ্ছিক স্তর (binding live, toggle default OFF)

- `wrangler.toml`-এ `[ai] binding = "AI"` রাখা আছে; মডেল
  `@cf/meta/llama-3.3-70b-instruct-fp8-fast` (`AI_SUMMARY_MODEL` env দিয়ে বদলানো যায়)।
- **Toggle `aiSummary` default OFF** (meta `ai_summary='0'`, `/api/config`-এ দেখা যায়) —
  ON না করলে কোনো AI call হয় না, neurons খরচও নয়।
- ফ্রি সীমা **১০,০০০ neurons/দিন** (00:00 UTC reset; free plan-এ শেষ হলে error, বিল নয়)।
  তাই এক cron invocation / এক `all` regenerate-এ সর্বোচ্চ ৫টি AI call, শুধু
  বদলানো/নতুন ও পূর্ণ-তথ্যের খবরে; বাকি extractive।
- **Quota শেষ/ব্যর্থ হলে extractive fallback।** AI output যাচাই হয়: প্রতিটি সংখ্যা
  মূল লেখায় না থাকলে (বানানো সংখ্যা) পুরো AI সামারি বাতিল হয়ে extractive বসে।
  সফল হলে `method: "workers-ai"`।
- ⚠️ **আসল AI call এখনো পরীক্ষা করা হয়নি** (toggle ON করা হয়নি)।
  Mock দিয়ে fallback/যাচাই পথ unit test-এ পরীক্ষা করা। মডেলের বাংলা মান ও আসল
  neurons খরচ toggle ON করার পর মেপে দেখতে হবে।

Push: FCM এখনো যুক্ত নয় — admin push `push_queue`-তে `queued_fcm_pending` হিসেবে জমে/log হয়,
পাঠানো হয়েছে বলে দাবি করা হয় না। Firebase project তৈরি আছে (Google login চালু);
queue থেকে FCM পাঠানো পরে যুক্ত হবে।

## Source (audit v1 + ২৯ ডিসেম্বর ২০২৬ sitemap যাচাই)

- RSS (enabled): প্রথম আলো, আজকের পত্রিকা, রাইজিংবিডি, অর্থসূচক, ঢাকা পোস্ট, জাগো নিউজ ২৪।
  ⚠️ রাইজিংবিডি এই local network থেকে Cloudflare challenge-এ HTTP 403 দিয়েছে (audit-এ feed টাটকা যাচাই ছিল)।
  Bypass করা হয়নি; Worker থেকে fetch-এ অবস্থা বদলাতে পারে — health-এ ধরা পড়বে।
- Sitemap (enabled, robots.txt ঘোষিত + fetch যাচাই ২৯ ডিসেম্বর ২০২৬):
  যুগান্তর `https://www.jugantor.com/news_sitemap.xml` (HTTP 200, ৫০০ url, টাটকা),
  TBS বাংলা `https://www.tbsnews.net/bangla/googlenews.xml` (HTTP 200, ১৭৩ url, bn, টাটকা)।
- Sitemap (বন্ধ): বাংলানিউজ২৪ — robots.txt-এ daily sitemap ঘোষিত, কিন্তু fetch challenge/ব্যর্থ,
  তাই `enabled:false`। সমকাল (robots 403) ও ইত্তেফাক (robots challenge) — URL যাচাই হয়নি,
  অনুমানে বসানো হয়নি: `url:null` + TODO, `enabled:false`।
- নিজের (enabled, পুরো লেখা): দরকারপাতা, প্রত্নালাপ, আমদানি রপ্তানি (শেষটা এখনো খালি)।

## Ingestion নকশা ও Workers ফ্রি সীমার সতর্কতা

- Cron প্রতি ১৫ মিনিট, enabled source **৩ shard-এ ভাগ** — এক invocation-এ ~৪-৫ source,
  প্রতি source ~৪৫ মিনিটে একবার। একবারে সব source টানা হয় না। Shard ঘূর্ণন
  সমান (epoch-এর ১৫-মিনিট খণ্ড ধরে ০,১,২,০…), আর কোন source কোন shard-এ তা
  source id-র hash-এ স্থির — source on/off বা তালিকার ক্রমে ভাগ বদলায় না।
- Cluster: **centroid-ভিত্তিক মিল** (শৃঙ্খল A~B, B~C-তে আলাদা ঘটনা
  মেশে না), **স্থির id** সবচেয়ে পুরোনো সদস্য story-ভিত্তিক (সদস্য
  যোগ/বাদে id এক; anchor-টাই মুছে গেলে পরের rebuild-এ id বদলাতে
  পারে — স্থায়ী registry ছাড়া এড়ানো যায় না), তুলনার মিল/পার্থক্যে
  stemmer (ছাড়াবে/ছাড়াতে একই মূল)। জানালা প্রথম সদস্য থেকে ৪৮ ঘণ্টা।
- Health: ০-item source `ok:false, status:"empty"`; বন্ধ/URL-হীন/
  ব্যর্থ/বাসি (৪ ঘণ্টা+ সফল নয়) আলাদা status — home/config/sources-এ।
  তারিখহীন বাইরের খবর ingestion-এ বাদ; ভবিষ্যতের তারিখ clamp হয়।
  পুরোনো খবর মোছা `datetime(published_at)` তুলনায় (string নয়)।
  `USER_AGENT`-এ ব্যক্তিগত email নেই (`KhoborPataBot/1.4`)।
- বিভাগ: শিরোনামে শক্তিশালী trade শব্দ (কাস্টমস/আমদানি/রপ্তানি/বন্দর/শুল্ক)
  থাকলে trade-customs (raw বিভাগ যাই বলুক); বাকিটা শব্দ-সীমানা ও ওজনভিত্তিক
  scoring (দলিল/গান্ধী জাতীয় substring ভুল নয়, একা "টাকা" অর্থনীতি নয়)।
- জেলা: শিরোনামে জেলা/উপজেলা (৩০০+ উপজেলার অভিধান, দ্ব্যর্থক নাম বাদ) ->
  URL path-এর জেলা slug -> summary; বানান একরূপ ("রাঙ্গামাটি")।
- প্রতি source সর্বোচ্চ ৪০ item (নিজের ২০), XML সর্বোচ্চ ~৭ লাখ অক্ষর কেটে parse,
  timeout-এ একবার retry (403-এ নয়)।
- ⚠️ **CPU সতর্কতা:** Cloudflare Workers free plan-এর CPU সীমা ঐতিহাসিকভাবে খুব কম (~10ms)।
  বড় XML parse/cluster সেই সীমায় আটকাতে পারে — shard + item/XML সীমা দিয়ে ঝুঁকি কমানো হয়েছে,
  live cron চলছে; CPU/row ব্যবহার মাঝে মাঝে মেপে দেখতে হবে। সীমা ছাড়ালে বিকল্প:
  shard আরও ছোট করা, ingestion আলাদা করে (যেমন GitHub Actions থেকে D1-তে লেখা),
  বা Workers Paid — সিদ্ধান্ত তখনকার।
- D1 free সীমা (সারি পড়া/লেখা) ও KV সীমার হিসাবও মাঝে মাঝে যাচাই করতে হবে।

## Deploy (live; নতুন deploy Easin-এর অনুমতিতে)

Worker `khoborpata-api`, D1 `khoborpata-db` ও `ADMIN_TOKEN`
secret ইতিমধ্যে তৈরি ও live; id `wrangler.toml`-এ বসানো আছে
(KV namespace তৈরি আছে কিন্তু binding সরানো — code-এ ব্যবহার নেই)
(Patrika-র Worker/সম্পদ ছোঁয়া যাবে না)। Code বদলের পর নতুন deploy:

```bash
# backend/ ফোল্ডার থেকে; nsdnirob.93 অ্যাকাউন্টে login থাকতে হবে
node --test test/*.test.js   # আগে সব test pass যাচাই
npx wrangler deploy          # একই Worker khoborpata-api হালনাগাদ হবে
# schema বদলালে তবেই: npx wrangler d1 execute khoborpata-db --remote --file=schema.sql
```

Deploy-এর পর `/api/config`, `/api/home`, `/admin` খুলে যাচাই করতে হবে।
Firebase: আলাদা project তৈরি, Google login চালু; FCM push ও user sync পরে।

## ফাইল

- `src/config.js` — source/বিভাগ/জেলা/limit (sitemap প্রমাণসহ মন্তব্য)
- `src/districts.js` — উপজেলা->জেলা অভিধান, URL slug, বানান একরূপ করা
- `src/parse.js` — RSS/Atom + news sitemap parser
- `src/normalize.js` — সময়/বিভাগ/জেলা/dedup/cluster/তুলনা তথ্য
- `src/summary.js` — auto summary pipeline (extractive + ঐচ্ছিক Workers AI fallback)
- `src/ingest.js` — fetch + health + cron shard
- `src/app.js` — API + admin router (Worker ও dev একই logic)
- `src/admin-page.js` — static admin পাতা
- `src/store.js` — memory ও D1 store
- `src/worker.js` — Cloudflare Worker entry (fetch + scheduled)
- `dev/server.js` — local Node dev server
- `scripts/ingest.mjs` — আসল ingestion করে `seed.json`
- `schema.sql`, `wrangler.toml`, `test/backend.test.js`, `test/summary.test.js`, `test/audit-fixes.test.js`, `test/v140-audit.test.js`, `seed.json`
