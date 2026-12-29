# খবরপাতা Backend (MVP)

অল-ইন-ওয়ান বাংলা নিউজ অ্যাপের backend: RSS/Atom + Google News sitemap ingestion,
normalize, duplicate বাদ, একই ঘটনার cluster, JSON API, admin panel।
**Deploy এখনো হয়নি** — এটি শুধু local code + পরীক্ষা। বাইরের dependency নেই (Node 18+ / Cloudflare Workers)।

## সিদ্ধান্ত ও সীমানা (Easin, ২৯ ডিসেম্বর ২০২৬)

- Deploy হবে **nsdnirob.93** অ্যাকাউন্টে (Cloudflare ও Firebase দুটোই), ফ্রি serverless:
  Cloudflare Workers + D1/KV + cron; পরে Firebase Spark (Google login/FCM/user sync)।
- ওই Cloudflare account-এর আগের **Patrika Pro license Worker (`patrika-pro-license`) ও অন্য Worker
  একদম ছোঁয়া যাবে না**। খবরপাতার জন্য আলাদা নতুন Worker **`khoborpata-api`**,
  আলাদা D1 database **`khoborpata-db`**, আলাদা KV namespace।
- Firebase-এ আগের **dorkarpata-forum** project-এ মেশানো যাবে না — আলাদা নতুন project হবে।
- **Deploy ধাপে Easin-এর sign-in লাগতে পারে** (Cloudflare/Firebase login, wrangler auth)।
  সেই ধাপ তাঁর অনুমতি/উপস্থিতি ছাড়া করা যাবে না।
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
| `GET /api/config` | configVersion, ১৫ বিভাগ, ৬৪ জেলা, source তালিকা, breaking pin, mapping, **সর্বশেষ ingestion সময়, appUpdate manifest** |
| `GET /api/app-update` | app update manifest `{versionCode, versionName, apkUrl, notes, mandatory}` + configVersion; `apkUrl: null` = update নেই |
| `GET /api/home` | অ্যাপের Feed schema (generatedAt/sources/stories/clusters, slim story, breakingId) — ধীর নেটের জন্য হালকা |
| `GET /api/latest?limit=&source=&district=` | সময় অনুযায়ী খবর |
| `GET /api/categories/:id` | বিভাগের খবর (id: national, politics, economy, trade-customs, international, district, sports, entertainment, technology, education, jobs, health, religion, history-feature, video) |
| `GET /api/story/:id` | খবরের detail; নিজের হলে পুরো `bodyText`, বাইরের হলে null + মূল লিংক; একই ঘটনার অন্য source |
| `GET /api/cluster/:id` | তুলনা: প্রতিটি পত্রিকার headline/summary/সময়/মূল লিংক, timeline (প্রথম থেকে কত মিনিট পরে), মিলের শব্দ (`commonWords`), প্রতিটির আলাদা শব্দ (`uniqueWords`) |
| `GET /api/sources` | source + health (শেষ সফল/ব্যর্থ, item সংখ্যা) |
| `GET /api/search?q=` | headline/summary-তে খোঁজা |
| `GET /admin` | static admin পাতা |
| `GET/POST /api/admin/*` | token-protected (`Authorization: Bearer <ADMIN_TOKEN>`): source on/off, ব্রেকিং pin, takedown, বিভাগ mapping, push queue, **AI সামারি toggle + সামারি regenerate, app-update manifest** (`POST /api/admin/app-update`)। **প্রতিটি বদলে configVersion বাড়ে** |

## App update manifest ও config sync

`GET /api/app-update` অ্যাপের version-check manifest দেয়:

```json
{ "versionCode": 1, "versionName": "0.1.0-mvp", "apkUrl": null,
  "notes": "", "mandatory": false, "configVersion": 1 }
```

- **অ্যাপের নিয়ম:** ইনস্টল করা `versionCode` manifest-এর চেয়ে কম **এবং**
  `apkUrl` non-null হলেই update দেখাবে (`mandatory: true` হলে জোর করে)।
  `apkUrl: null` হলে version যাই হোক, update নেই।
- **Default সৎ অবস্থা:** ২৯ ডিসেম্বর ২০২৬-এ `android/app/build.gradle.kts`-এ
  `versionCode = 1`, `versionName = "0.1.0-mvp"` — প্রকাশিত APK এখনো নেই,
  তাই default `apkUrl: null` (বানানো update নয়)। Android version বাড়লে
  (যেমন 1.1.0) manifest-এ **আসল** নতুন versionCode/versionName বসাতে হবে।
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

### নতুন APK প্রকাশের ধাপ (deploy-এর পর)

1. Android-এ `versionCode` আগের চেয়ে বাড়িয়ে (যেমন 1 → 2) ও `versionName`
   মিলিয়ে (যেমন `"1.1.0"`) **একই signing key** দিয়ে signed APK বানানো —
   key বদলালে পুরোনো ইনস্টলের ওপর update বসবে না।
2. APK এমন https জায়গায় রাখা যেখান থেকে login ছাড়া সরাসরি নামানো যায়
   (যেমন GitHub Release asset, Cloudflare R2 public bucket, নিজের hosting)।
   **Hosting এখনো বেছে নেওয়া হয়নি; Worker নিজে APK রাখে/পরিবেশন করে না** —
   manifest শুধু লিংক দেয়। লিংক ব্রাউজারে নামিয়ে যাচাই করা।
3. Admin API দিয়ে manifest প্রকাশ (token secret; partial পাঠালেও চলে —
   দেওয়া field-ই বদলায়):

   ```bash
   curl -X POST https://<worker-host>/api/admin/app-update \
     -H "Authorization: Bearer <ADMIN_TOKEN>" \
     -H "Content-Type: application/json" \
     -d '{"versionCode":2,"versionName":"1.1.0","apkUrl":"https://…/khoborpata-1.1.0.apk","notes":"কী নতুন","mandatory":false}'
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

**Deploy-এর পর যা চালু হবে:** deploy + schema + `ADMIN_TOKEN` secret বসলে
`/api/app-update` workers.dev ঠিকানায় default manifest (`apkUrl: null`)
দেবে, admin POST দিয়ে manifest বদলানো যাবে, আর cron ingestion-এর প্রথম
সফল shard-এর পর থেকে `/api/config`-এর `lastIngestionAt` ভরতে থাকবে।
Deploy-এর আগে এ সব শুধু local dev server-এ (`ADMIN_TOKEN=local-test node dev/server.js`)।
আগের তৈরি D1-তে `app_update` সারি না থাকলেও code default ব্যবহার করে;
প্রথম admin বদলেই সারি তৈরি হয় (schema আবার চালানোও নিরাপদ, `INSERT OR IGNORE`)।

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
- **তথ্য কম হলে** (ইনপুট <৪০০ অক্ষর বা bullet <৩):
  সামারি ছোট হয় ও `limited: true` — অ্যাপে "সীমিত তথ্যের ভিত্তিতে" দেখানোর জন্য।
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

### Workers AI ঐচ্ছিক স্তর (deploy ছাড়া চালু হবে না)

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
- ⚠️ **আসল AI call local-এ পরীক্ষা করা হয়নি** (binding নেই; deploy + toggle ON লাগবে)।
  Mock দিয়ে fallback/যাচাই পথ unit test-এ পরীক্ষা করা। মডেলের বাংলা মান ও আসল
  neurons খরচ deploy-এর পর মেপে দেখতে হবে।

Push: FCM এখনো যুক্ত নয় — admin push `push_queue`-তে `queued_fcm_pending` হিসেবে জমে/log হয়,
পাঠানো হয়েছে বলে দাবি করা হয় না। Firebase project তৈরি হলে queue থেকে FCM পাঠানো যুক্ত হবে।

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
  প্রতি source ~৪৫ মিনিটে একবার। একবারে সব source টানা হয় না।
- প্রতি source সর্বোচ্চ ৪০ item (নিজের ২০), XML সর্বোচ্চ ~৭ লাখ অক্ষর কেটে parse,
  timeout-এ একবার retry (403-এ নয়)।
- ⚠️ **CPU সতর্কতা:** Cloudflare Workers free plan-এর CPU সীমা ঐতিহাসিকভাবে খুব কম (~10ms)।
  বড় XML parse/cluster সেই সীমায় আটকাতে পারে — shard + item/XML সীমা দিয়ে ঝুঁকি কমানো হয়েছে,
  কিন্তু deploy-এর পর আসল CPU ব্যবহার মেপে দেখতে হবে। সীমা ছাড়ালে বিকল্প: shard আরও ছোট করা,
  ingestion আলাদা করে (যেমন GitHub Actions থেকে D1-তে লেখা), বা Workers Paid — সিদ্ধান্ত তখনকার।
  এই সতর্কতা না মেপে "ফ্রি-তে চলবেই" দাবি করা যাবে না।
- D1 free সীমা (সারি পড়া/লেখা) ও KV সীমাও deploy-এর আগে বর্তমান হিসাব যাচাই করতে হবে।

## Deploy নির্দেশ (এখন করা হয়নি; Easin-এর sign-in লাগতে পারে)

```bash
# 1) nsdnirob.93 অ্যাকাউন্টে login (Easin-এর sign-in লাগতে পারে)
npx wrangler login
# 2) আলাদা নতুন D1 + KV তৈরি (Patrika-র কিছু ছোঁয়া নয়)
npx wrangler d1 create khoborpata-db
npx wrangler kv namespace create CONFIG_KV
# 3) পাওয়া id দুটো wrangler.toml-এর placeholder-এ বসানো
# 4) schema চালানো
npx wrangler d1 execute khoborpata-db --remote --file=schema.sql
# 5) admin token secret (code-এ আসল secret কখনো নয়)
npx wrangler secret put ADMIN_TOKEN
# 6) deploy — নতুন Worker khoborpata-api (workers.dev subdomain)
npx wrangler deploy
```

Firebase (পরে, আলাদা নতুন project — dorkarpata-forum নয়): Google login, FCM push, user sync।
Spark free plan, card লাগে না; project তৈরিতে Easin-এর sign-in লাগতে পারে।

## ফাইল

- `src/config.js` — source/বিভাগ/জেলা/limit (sitemap প্রমাণসহ মন্তব্য)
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
- `schema.sql`, `wrangler.toml`, `test/backend.test.js`, `test/summary.test.js`, `seed.json`
