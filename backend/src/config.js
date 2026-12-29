// খবরপাতা backend — স্থির config (source audit v1, ২৯ ডিসেম্বর ২০২৬ অনুযায়ী)
// নিয়ম: অনুমানে URL নয়। sitemap URL শুধু robots.txt-এ ঘোষিত ও fetch-যাচাই হলেই enabled।

export const CATEGORIES = [
  { id: "national", name: "জাতীয়" },
  { id: "politics", name: "রাজনীতি" },
  { id: "economy", name: "অর্থনীতি ও ব্যবসা" },
  { id: "trade-customs", name: "আমদানি-রপ্তানি ও কাস্টমস" },
  { id: "international", name: "আন্তর্জাতিক" },
  { id: "district", name: "জেলা" },
  { id: "sports", name: "খেলা" },
  { id: "entertainment", name: "বিনোদন" },
  { id: "technology", name: "প্রযুক্তি" },
  { id: "education", name: "শিক্ষা" },
  { id: "jobs", name: "চাকরি" },
  { id: "health", name: "স্বাস্থ্য" },
  { id: "religion", name: "ধর্ম" },
  { id: "history-feature", name: "ইতিহাস ও ফিচার" },
  { id: "video", name: "ভিডিও" },
];
export const CATEGORY_IDS = new Set(CATEGORIES.map((c) => c.id));

// বাংলাদেশের ৬৪ জেলা (headline থেকে জেলা চেনার জন্য)
export const DISTRICTS = [
  "ঢাকা", "গাজীপুর", "নারায়ণগঞ্জ", "টাঙ্গাইল", "কিশোরগঞ্জ", "মানিকগঞ্জ", "মুন্সীগঞ্জ",
  "রাজবাড়ী", "মাদারীপুর", "গোপালগঞ্জ", "ফরিদপুর", "শরীয়তপুর", "নরসিংদী",
  "চট্টগ্রাম", "কক্সবাজার", "রাঙ্গামাটি", "বান্দরবান", "খাগড়াছড়ি", "ফেনী", "নোয়াখালী",
  "লক্ষ্মীপুর", "চাঁদপুর", "কুমিল্লা", "ব্রাহ্মণবাড়িয়া",
  "রাজশাহী", "নাটোর", "নওগাঁ", "চাঁপাইনবাবগঞ্জ", "পাবনা", "সিরাজগঞ্জ", "বগুড়া", "জয়পুরহাট",
  "খুলনা", "যশোর", "সাতক্ষীরা", "বাগেরহাট", "নড়াইল", "মাগুরা", "ঝিনাইদহ", "কুষ্টিয়া",
  "চুয়াডাঙ্গা", "মেহেরপুর",
  "বরিশাল", "পটুয়াখালী", "ভোলা", "পিরোজপুর", "বরগুনা", "ঝালকাঠি",
  "সিলেট", "মৌলভীবাজার", "হবিগঞ্জ", "সুনামগঞ্জ",
  "রংপুর", "দিনাজপুর", "কুড়িগ্রাম", "গাইবান্ধা", "নীলফামারী", "পঞ্চগড়", "ঠাকুরগাঁও", "লালমনিরহাট",
  "ময়মনসিংহ", "জামালপুর", "শেরপুর", "নেত্রকোণা",
]; // মোট ৬৪

// type: rss | sitemap | own ; own=true হলে পুরো লেখা native reader-এ যাবে
export const SOURCES = [
  // --- RSS যাচাই করা ৬ বাইরের (audit Grade A/B) ---
  { id: "prothomalo", name: "প্রথম আলো", type: "rss", own: false, enabled: true,
    url: "https://www.prothomalo.com/feed/", proof: "audit 29 Dec 2026: টাটকা feed খুলে যাচাই" },
  { id: "ajkerpatrika", name: "আজকের পত্রিকা", type: "rss", own: false, enabled: true,
    url: "https://www.ajkerpatrika.com/feed", proof: "audit 29 Dec 2026: টাটকা feed খুলে যাচাই" },
  { id: "risingbd", name: "রাইজিংবিডি", type: "rss", own: false, enabled: true,
    url: "https://www.risingbd.com/rss/rss.xml", proof: "audit 29 Dec 2026: টাটকা feed খুলে যাচাই" },
  { id: "arthosuchak", name: "অর্থসূচক", type: "rss", own: false, enabled: true,
    url: "https://arthosuchak.com/feed/", proof: "audit 29 Dec 2026: feed খুলে যাচাই" },
  { id: "dhakapost", name: "ঢাকা পোস্ট", type: "rss", own: false, enabled: true,
    url: "https://www.dhakapost.com/rss/rss.xml", proof: "audit 29 Dec 2026: টাটকা feed খুলে যাচাই" },
  { id: "jagonews24", name: "জাগো নিউজ ২৪", type: "rss", own: false, enabled: true,
    url: "https://www.jagonews24.com/rss/rss.xml", proof: "audit 29 Dec 2026: টাটকা feed খুলে যাচাই" },

  // --- Sitemap-উদ্ধার ৫ ---
  // যুগান্তর: robots.txt (29 Dec 2026 fetch, HTTP 200) ঘোষণা করেছে
  //   Sitemap: https://www.jugantor.com/news_sitemap.xml
  // ওই URL fetch করে যাচাই: HTTP 200, 500 url, সর্বশেষ 2026-12-29T08:48:33+06:00, news:title আছে।
  { id: "jugantor", name: "যুগান্তর", type: "sitemap", own: false, enabled: true,
    url: "https://www.jugantor.com/news_sitemap.xml",
    proof: "robots.txt ঘোষিত + 29 Dec 2026 fetch HTTP 200, টাটকা news:title/publication_date যাচাই" },
  // TBS বাংলা: robots.txt (29 Dec 2026, HTTP 200) ঘোষণা করেছে
  //   Sitemap: https://www.tbsnews.net/bangla/googlenews.xml
  // fetch যাচাই: HTTP 200, 173 url, সর্বশেষ 2026-12-29T08:20:00+06:00, language bn।
  { id: "tbsbangla", name: "TBS বাংলা", type: "sitemap", own: false, enabled: true,
    url: "https://www.tbsnews.net/bangla/googlenews.xml",
    proof: "robots.txt ঘোষিত + 29 Dec 2026 fetch HTTP 200, টাটকা bn news:title যাচাই" },
  // বাংলানিউজ২৪: robots.txt (29 Dec 2026, HTTP 200) ঘোষণা করেছে
  //   Sitemap: https://www.banglanews24.com//daily-sitemap/sitemap-section.xml
  // কিন্তু ওই URL fetch করা যায়নি (সংযোগ ব্যর্থ / sitemap.xml-এ Cloudflare challenge 403)।
  // URL-এর প্রমাণ robots ঘোষণা, তবু ingestion যাচাই না হওয়ায় enabled:false।
  { id: "banglanews24", name: "বাংলানিউজ২৪", type: "sitemap", own: false, enabled: false,
    url: "https://www.banglanews24.com/daily-sitemap/sitemap-section.xml",
    proof: "robots.txt ঘোষিত (দ্বৈত slashসহ); fetch যাচাই হয়নি — TODO: challenge ছাড়া fetch হলে enabled করা" },
  // সমকাল: robots.txt fetch-এ HTTP 403 (29 Dec 2026)। অনুমানে URL বসানো হয়নি।
  { id: "samakal", name: "সমকাল", type: "sitemap", own: false, enabled: false, url: null,
    proof: "TODO: robots.txt 403; অফিসিয়াল sitemap URL যাচাই বাকি" },
  // ইত্তেফাক: robots.txt Cloudflare challenge (HTTP 403, 29 Dec 2026)। অনুমানে URL বসানো হয়নি।
  { id: "ittefaq", name: "ইত্তেফাক", type: "sitemap", own: false, enabled: false, url: null,
    proof: "TODO: robots.txt challenge-এ আটকা; অফিসিয়াল sitemap URL যাচাই বাকি" },

  // --- নিজের ৩ (native reader, পুরো লেখা) ---
  { id: "dorkarpata", name: "দরকারপাতা", type: "own", own: true, enabled: true,
    url: "https://dorkarpata.blogspot.com/feeds/posts/default?alt=rss", proof: "নিজের সাইট, audit Grade A" },
  { id: "pratnalap", name: "প্রত্নালাপ", type: "own", own: true, enabled: true,
    url: "https://pratnalap.blogspot.com/feeds/posts/default?alt=rss", proof: "নিজের সাইট, audit Grade A" },
  { id: "amdaniroptani", name: "আমদানি রপ্তানি", type: "own", own: true, enabled: true,
    url: "https://amdaniroptani.blogspot.com/feeds/posts/default?alt=rss",
    proof: "নিজের সাইট; audit-এ feed খালি ছিল, post শুরু হলে আসবে" },
  // BBC/DW licence ঝুঁকিতে বাদ (audit ৬.২) — config-এই নেই।
];

// App update manifest-এর default (D1 meta-তে manifest না থাকলে)।
// সৎ অবস্থা (29 Dec 2026): backend live deploy হয়েছে, অ্যাপের বর্তমান
// সংস্করণ v1.3.0 / versionCode 5; live manifest-এ আগের প্রকাশিত
// 1.2.1 / code 4 আছে। Default-এ apkUrl=null রাখা হয়েছে যাতে D1 meta
// হারালেও বানানো update prompt না যায় (apkUrl null = update নেই)।
// নতুন APK প্রকাশে admin API দিয়ে আসল versionCode/versionName +
// https apkUrl বসাতে হবে; এখানে বানানো update বসানো যাবে না।
export const DEFAULT_APP_UPDATE = {
  versionCode: 5,
  versionName: "1.3.0",
  apkUrl: null,
  notes: "",
  mandatory: false,
};

/** Manifest যাচাই + পরিষ্কার করা। input-এর দেওয়া field-গুলো base-এর ওপর বসে
 *  (admin partial update ও D1 থেকে পড়া — দুটোতেই একই নিয়ম)।
 *  ফেরত: {ok:true, value} | {ok:false, error} */
export function normalizeAppUpdate(input, base = DEFAULT_APP_UPDATE) {
  if (!input || typeof input !== "object" || Array.isArray(input))
    return { ok: false, error: "bad-app-update" };
  const v = { ...base };
  for (const k of ["versionCode", "versionName", "apkUrl", "notes", "mandatory"])
    if (k in input) v[k] = input[k];

  if (!Number.isInteger(v.versionCode) || v.versionCode < 1 || v.versionCode > 2_100_000_000)
    return { ok: false, error: "bad-version-code" };
  if (typeof v.versionName !== "string" || !v.versionName.trim() || v.versionName.trim().length > 32)
    return { ok: false, error: "bad-version-name" };
  v.versionName = v.versionName.trim();

  if (v.apkUrl === null || v.apkUrl === undefined || v.apkUrl === "") v.apkUrl = null;
  else {
    if (typeof v.apkUrl !== "string" || v.apkUrl.trim().length > 2048)
      return { ok: false, error: "bad-apk-url" };
    let u;
    try { u = new URL(v.apkUrl.trim()); } catch { return { ok: false, error: "bad-apk-url" }; }
    if (u.protocol !== "https:") return { ok: false, error: "apk-url-must-be-https" };
    v.apkUrl = u.toString();
  }

  if (typeof v.notes !== "string" || v.notes.length > 1000)
    return { ok: false, error: "bad-notes" };
  if (typeof v.mandatory !== "boolean")
    return { ok: false, error: "bad-mandatory" };
  // জোর করে update, অথচ নামানোর জায়গা নেই — এমন manifest প্রকাশ করা যাবে না
  if (v.mandatory && !v.apkUrl)
    return { ok: false, error: "mandatory-requires-apk-url" };
  return { ok: true, value: v };
}

// Bot পরিচয়: ব্যক্তিগত email প্রকাশ্যে নয় (audit #৪২) — যোগাযোগের
// পথ API root; সংস্করণ backend-এর সঙ্গে মিলিয়ে হালনাগাদ রাখতে হবে
export const USER_AGENT =
  "KhoborPataBot/1.4 (Bangla news aggregator; headline+summary+link only; +https://khoborpata-api.nsdnirob-93.workers.dev/)";

export const LIMITS = {
  perSourceItems: 40,      // এক ingestion-এ প্রতি source সর্বোচ্চ item (CPU বাঁচাতে)
  ownItems: 20,
  maxXmlChars: 700_000,    // বড় feed/sitemap কেটে parse (অসম্পূর্ণ শেষ item বাদ পড়ে)
  summaryChars: 280,       // বাইরের খবরের summary সীমা (copyright)
  ownBodyChars: 20_000,    // নিজের লেখার plain-text সীমা
  clusterWindowHours: 48,  // একই ঘটনার জানালা: সব source-এর ৪৮ ঘণ্টার খবর একসঙ্গে cluster
  clusterMaxStories: 800,  // cluster rebuild-এ সাম্প্রতিক সর্বোচ্চ story (D1 load-ও এই সীমা)
  fetchTimeoutMs: 15_000,
};
