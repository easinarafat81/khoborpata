import { test } from "node:test";
import assert from "node:assert/strict";
import { parseFeed, parseSitemap } from "../src/parse.js";
import {
  buildClusters, dedupe, detectDistrict, headlineTokens, mapCategory,
  normalizeItem, toDhakaISO,
} from "../src/normalize.js";
import { handleRequest } from "../src/app.js";
import { d1Store, emptyState, loadStateFromD1, memoryStore } from "../src/store.js";
import { DISTRICTS, SOURCES } from "../src/config.js";

const RSS = `<?xml version="1.0"?><rss><channel>
<item><title><![CDATA[ঘন কুয়াশায় দৌলতদিয়া-পাটুরিয়ায় ফেরি বন্ধ]]></title>
<link>https://example.com/news/1?utm_source=fb</link>
<description>&lt;p&gt;ঘন কুয়াশার কারণে ফেরি চলাচল বন্ধ রয়েছে।&lt;/p&gt;</description>
<content:encoded><![CDATA[<p>${"পুরো লেখা ".repeat(200)}</p>]]></content:encoded>
<pubDate>Tue, 29 Dec 2026 02:00:00 +0000</pubDate>
<category>জাতীয়</category>
<media:content url="https://example.com/img1.jpg" medium="image"/></item>
<item><title>নোয়াখালীতে ক্রিকেট টুর্নামেন্ট শুরু</title>
<link>https://example.com/sports/2</link>
<description>খেলা শুরু হয়েছে</description>
<pubDate>Tue, 29 Dec 2026 08:24:51 +0600</pubDate></item>
</channel></rss>`;

const SITEMAP = `<?xml version="1.0"?><urlset xmlns:news="http://www.google.com/schemas/sitemap-news/0.9">
<url><loc>https://example.com/international/9</loc><news:news>
<news:publication_date>2026-12-29T08:48:33+06:00</news:publication_date>
<news:title>জম্মু-কাশ্মীরে তুষারধসে চার সেনা নিহত</news:title>
<news:keywords>ভারত, কাশ্মীর</news:keywords></news:news></url>
<url><loc>https://example.com/no-title</loc></url></urlset>`;

test("RSS parser: title/link/ছবি/বিভাগ/সময়", () => {
  const items = parseFeed(RSS);
  assert.equal(items.length, 2);
  assert.match(items[0].title, /ফেরি বন্ধ/);
  assert.equal(items[0].imageUrl, "https://example.com/img1.jpg");
  assert.deepEqual(items[0].categories, ["জাতীয়"]);
});

test("news sitemap parser: headline ছাড়া entry বাদ", () => {
  const { items, index } = parseSitemap(SITEMAP);
  assert.equal(index, null);
  assert.equal(items.length, 1);
  assert.match(items[0].title, /তুষারধসে/);
});

test("সময় Asia/Dhaka ISO-তে বদলায় (UTC ও +06 দুটোই)", () => {
  assert.equal(toDhakaISO("Tue, 29 Dec 2026 02:00:00 +0000"), "2026-12-29T08:00:00+06:00");
  assert.equal(toDhakaISO("2026-12-29T08:48:33+06:00"), "2026-12-29T08:48:33+06:00");
  assert.equal(toDhakaISO("ভুল তারিখ"), null);
});

test("বাইরের খবরে bodyText null ও summary ছোট; নিজের খবরে পুরো লেখা", () => {
  const item = parseFeed(RSS)[0];
  const ext = normalizeItem(item, { id: "x", name: "X", own: false });
  assert.equal(ext.bodyText, null);
  assert.ok(ext.summary.length <= 285);
  assert.equal(ext.url, "https://example.com/news/1"); // utm বাদ
  const own = normalizeItem(item, { id: "y", name: "Y", own: true });
  assert.ok(own.bodyText.length > 500);
});

test("বিভাগ mapping ও জেলা চেনা; জেলা তালিকা ৬৪টি", () => {
  assert.equal(DISTRICTS.length, 64);
  assert.equal(mapCategory(["sports"], "https://e.com/sports/1", "খেলা"), "sports");
  assert.equal(mapCategory([], "https://e.com/x", "আমদানি শুল্ক বাড়লো"), "trade-customs");
  assert.equal(detectDistrict("নোয়াখালীতে বৃষ্টি"), "নোয়াখালী");
  assert.equal(detectDistrict("কোনো জেলার নাম নেই"), null);
});

test("dedup: একই URL (utmসহ) ও একই headline বাদ", () => {
  const src = { id: "x", name: "X", own: false };
  const a = normalizeItem(parseFeed(RSS)[0], src);
  const b = { ...a, id: "s_dup" };
  const c = { ...a, id: "s_dup2", url: "https://example.com/other" };
  assert.equal(dedupe([a, b, c]).length, 1);
});

test("cluster: একই ঘটনা ভিন্ন পত্রিকায় মিলে, আলাদা খবর মিলে না", () => {
  const mk = (id, sourceId, title, t) => ({
    id, sourceId, sourceName: sourceId, title, summary: "", imageUrl: null,
    url: `https://e.com/${id}`, publishedAt: t, category: "national", district: null,
    own: false, bodyText: null,
  });
  const stories = [
    mk("s1", "risingbd", "ঘন কুয়াশায় দৌলতদিয়া পাটুরিয়া নৌরুটে ফেরি চলাচল বন্ধ", "2026-12-29T07:58:00+06:00"),
    mk("s2", "jagonews24", "ঘন কুয়াশায় দৌলতদিয়া-পাটুরিয়ায় ফেরি বন্ধ", "2026-12-29T08:22:00+06:00"),
    mk("s3", "prothomalo", "শেয়ারবাজারে সূচক বেড়েছে টানা তৃতীয় দিন", "2026-12-29T08:30:00+06:00"),
    mk("s4", "risingbd", "ঘন কুয়াশায় দৌলতদিয়া পাটুরিয়ায় ফেরি বন্ধ আবার", "2026-12-29T09:00:00+06:00"),
  ];
  const clusters = buildClusters(stories);
  assert.equal(clusters.length, 1);
  assert.ok(clusters[0].storyIds.includes("s1") && clusters[0].storyIds.includes("s2"));
  assert.ok(!clusters[0].storyIds.includes("s3"));
});

test("cluster: শুধু তারিখ/আজকের মিলে আলাদা ঘটনা এক হয় না", () => {
  const mk = (id, sourceId, title, t) => ({
    id, sourceId, sourceName: sourceId, title, summary: "", imageUrl: null,
    url: `https://e.com/${id}`, publishedAt: t, category: "national", district: null,
    own: false, bodyText: null,
  });
  const stories = [
    mk("p1", "jugantor", "আজকের নামাজের সময়সূচি: ২৯ ডিসেম্বর ২০২৬", "2026-12-29T05:00:00+06:00"),
    mk("p2", "jagonews24", "আজকের নামাজের সময়সূচি: ২৯ ডিসেম্বর ২০২৬", "2026-12-29T05:30:00+06:00"),
    mk("g1", "jugantor", "আজকের খেলা: ২৯ ডিসেম্বর ২০২৬", "2026-12-29T06:00:00+06:00"),
    mk("g2", "jagonews24", "টিভিতে আজকের খেলা, ২৯ ডিসেম্বর ২০২৬", "2026-12-29T06:30:00+06:00"),
    mk("t1", "prothomalo", "আজ টিভিতে যা দেখবেন (২৯ ডিসেম্বর, ২০২৬)", "2026-12-29T07:00:00+06:00"),
    mk("d1", "ajkerpatrika", "দিনের ছবি (২৯ ডিসেম্বর, ২০২৬)", "2026-12-29T07:30:00+06:00"),
    mk("s1", "jugantor", "আজকের স্বর্ণের দাম: ২৯ ডিসেম্বর ২০২৬", "2026-12-29T08:00:00+06:00"),
  ];
  const clusters = buildClusters(stories);
  const prayer = clusters.find((c) => c.storyIds.includes("p1"));
  assert.ok(prayer, "দুই পত্রিকার নামাজের সময়সূচি এক cluster হবে");
  assert.deepEqual([...prayer.storyIds].sort(), ["p1", "p2"]);
  for (const c of clusters)
    assert.ok(
      !(c.storyIds.some((id) => id.startsWith("p")) && c.storyIds.some((id) => !id.startsWith("p"))),
      "নামাজ cluster-এ খেলা/স্বর্ণ/ছবির খবর ঢুকবে না"
    );
});

test("headline token: বিভক্তির ভিন্ন রূপ একই token (ফেরি/ফেরির/ফেরিতে)", () => {
  assert.deepEqual([...headlineTokens("ফেরির চলাচল")], [...headlineTokens("ফেরিতে চলাচল")]);
  assert.ok(headlineTokens("কুয়াশায় দৌলতদিয়ার ফেরি").has("কুয়াশা"));
  assert.ok(headlineTokens("কুয়াশার কারণে দৌলতদিয়ায় ফেরি").has("দৌলতদিয়া"));
  assert.ok(headlineTokens("মহাসড়কে সংঘর্ষে নিহত ৭").has("মহাসড়ক"));
  assert.ok(headlineTokens("মহাসড়কে সংঘর্ষে নিহত ৭").has("৭")); // এক অঙ্কের সংখ্যাও তথ্য
  // তারিখ/আজকের token নয় — শুধু তারিখে ভুয়া মিল হবে না
  assert.deepEqual([...headlineTokens("আজকের খেলা: ২৯ ডিসেম্বর ২০২৬")], ["খেলা"]);
});

test("cluster regression: একই ঘটনা ৪ পত্রিকার ভিন্ন headline-এ এক cluster, sourceCount=4", () => {
  const mk = (id, sourceId, title, t) => ({
    id, sourceId, sourceName: sourceId, title, summary: "", imageUrl: null,
    url: `https://e.com/${id}`, publishedAt: t, category: "national", district: null,
    own: false, bodyText: null,
  });
  const stories = [
    mk("a1", "prothomalo", "কুয়াশায় ফেরি চলাচল বন্ধ, দুই পারে যানবাহনের সারি", "2026-12-29T07:10:00+06:00"),
    mk("a2", "jagonews24", "ঘন কুয়াশা: দৌলতদিয়া-পাটুরিয়ায় ফেরি বন্ধ", "2026-12-29T07:40:00+06:00"),
    mk("a3", "jugantor", "দৌলতদিয়ায় কুয়াশার কারণে ফেরি চলাচল বন্ধ", "2026-12-29T08:05:00+06:00"),
    mk("a4", "dhakapost", "কুয়াশার কারণে পাটুরিয়া ঘাটে ফেরি চলাচল বন্ধ", "2026-12-29T08:30:00+06:00"),
    // সম্পর্কহীন খবর একই সময়ে — cluster-এ ঢুকবে না
    mk("z1", "risingbd", "শেয়ারবাজারে সূচক বেড়েছে টানা তৃতীয় দিন", "2026-12-29T08:15:00+06:00"),
    mk("z2", "ajkerpatrika", "বিশ্ববিদ্যালয়ে ভর্তি পরীক্ষার ফল প্রকাশ", "2026-12-29T08:20:00+06:00"),
  ];
  const clusters = buildClusters(stories);
  assert.equal(clusters.length, 1);
  assert.equal(clusters[0].sourceCount, 4);
  assert.deepEqual([...clusters[0].storyIds].sort(), ["a1", "a2", "a3", "a4"]);
});

test("cluster: সব source-ই আসতে পারে (১১ পত্রিকা), আলাদা ঘটনা মেশে না, জানালা ৪৮ ঘণ্টা", () => {
  const mk = (id, sourceId, title, t = "2026-12-29T08:00:00+06:00") => ({
    id, sourceId, sourceName: sourceId, title, summary: "", imageUrl: null,
    url: `https://e.com/${id}`, publishedAt: t, category: "national", district: null,
    own: false, bodyText: null,
  });
  const headlines = [
    "কুয়াশায় ফেরি চলাচল বন্ধ, দুই পারে যানবাহনের সারি",
    "ঘন কুয়াশা: দৌলতদিয়া-পাটুরিয়ায় ফেরি বন্ধ",
    "দৌলতদিয়ায় কুয়াশার কারণে ফেরি চলাচল বন্ধ",
    "কুয়াশার কারণে পাটুরিয়া ঘাটে ফেরি চলাচল বন্ধ",
    "ঘন কুয়াশায় দৌলতদিয়া-পাটুরিয়া নৌরুটে ফেরি চলাচল বন্ধ রয়েছে",
    "কুয়াশায় বন্ধ দৌলতদিয়ার ফেরি, ভোগান্তিতে যাত্রীরা",
    "দৌলতদিয়া-পাটুরিয়া নৌরুটে ফেরি বন্ধ, আটকা ৩৫০ যানবাহন",
    "কুয়াশায় পাটুরিয়ায় ফেরি চলাচল বন্ধ",
    "ফেরি বন্ধ দৌলতদিয়া-পাটুরিয়ায়, দুর্ভোগে যাত্রী",
    "ঘন কুয়াশায় বন্ধ ফেরি, ঘাটে যানবাহনের জট",
    "পাটুরিয়া ঘাটে কুয়াশায় ফেরি বন্ধ রয়েছে",
  ];
  const sources = ["prothomalo", "ajkerpatrika", "risingbd", "arthosuchak",
    "dhakapost", "jagonews24", "jugantor", "tbsbangla", "dorkarpata",
    "pratnalap", "amdaniroptani"];
  const eleven = headlines.map((h, i) => mk("e" + i, sources[i], h));
  const clusters = buildClusters(eleven);
  assert.equal(clusters.length, 1);
  assert.equal(clusters[0].sourceCount, 11);

  // সাধারণ শব্দ (নিহত/আগুন/দাম) মিললেও আলাদা জেলার আলাদা ঘটনা এক নয়
  const separate = [
    mk("x1", "prothomalo", "ঢাকায় সড়ক দুর্ঘটনায় নিহত ৩, আহত ৫"),
    mk("x2", "jagonews24", "চট্টগ্রামে সড়ক দুর্ঘটনায় নিহত ৫"),
    mk("x3", "jugantor", "খুলনায় আগুনে পুড়লো ১০ দোকান"),
    mk("x4", "dhakapost", "রাজশাহীতে আগুনে পুড়লো গুদাম, নিহত ২"),
    mk("x5", "risingbd", "স্বর্ণের দাম বাড়লো আবার"),
    mk("x6", "ajkerpatrika", "চালের দাম বাড়লো বাজারে"),
  ];
  assert.equal(buildClusters(separate).length, 0);

  // ৪০ ঘণ্টা ব্যবধানের একই ঘটনা এক cluster, ৫০ ঘণ্টা ব্যবধানে নয়
  const timed = (t1) => [
    mk("t1", "prothomalo", "ঘন কুয়াশায় দৌলতদিয়া পাটুরিয়ায় ফেরি বন্ধ", t1),
    mk("t2", "jagonews24", "কুয়াশায় দৌলতদিয়া-পাটুরিয়া নৌরুটে ফেরি চলাচল বন্ধ",
      "2026-12-29T08:00:00+06:00"),
  ];
  assert.equal(buildClusters(timed("2026-12-27T16:00:00+06:00")).length, 1);
  assert.equal(buildClusters(timed("2026-12-27T06:00:00+06:00")).length, 0);
});

test("API: config/home/cluster/search + admin auth ও version বাড়া", async () => {
  const state = emptyState();
  const mk = (id, sourceId, title, t) => ({
    id, sourceId, sourceName: sourceId, title, summary: "সংক্ষেপ", imageUrl: null,
    url: `https://e.com/${id}`, publishedAt: t, category: "national", district: null,
    own: false, bodyText: null, rawCategory: "",
  });
  state.stories = [
    mk("s1", "risingbd", "ঘন কুয়াশায় দৌলতদিয়া পাটুরিয়ায় ফেরি বন্ধ", "2026-12-29T07:58:00+06:00"),
    mk("s2", "jagonews24", "ঘন কুয়াশায় দৌলতদিয়া-পাটুরিয়া নৌরুটে ফেরি চলাচল বন্ধ", "2026-12-29T08:22:00+06:00"),
  ];
  state.clusters = buildClusters(state.stories);
  const env = { ADMIN_TOKEN: "test-token" };
  const get = async (p, headers = {}) =>
    (await handleRequest(new Request("http://x" + p, { headers }), state, env, memoryStore(state)));

  const config = await (await get("/api/config")).json();
  assert.equal(config.configVersion, 1);
  assert.equal(config.categories.length, 15);
  assert.equal(config.districts.length, 64);

  const home = await (await get("/api/home")).json();
  assert.equal(home.stories.length, 2);
  assert.equal(home.stories[0].bodyText, null);
  assert.ok(Array.isArray(home.sources) && home.sources.length > 0);
  assert.ok(home.breakingId);

  assert.equal(state.clusters.length, 1);
  const cmp = await (await get("/api/cluster/" + state.clusters[0].id)).json();
  assert.equal(cmp.comparison.timeline.length, 2);
  assert.ok(cmp.comparison.timeline[1].minutesAfterFirst > 0);
  assert.ok(cmp.comparison.commonWords.length >= 2);

  const search = await (await get("/api/search?q=" + encodeURIComponent("ফেরি"))).json();
  assert.equal(search.stories.length, 2);

  // admin: token ছাড়া 401, tokenসহ বদলে version বাড়ে
  assert.equal((await get("/api/admin/state")).status, 401);
  const post = await handleRequest(new Request("http://x/api/admin/takedown", {
    method: "POST",
    headers: { authorization: "Bearer test-token", "content-type": "application/json" },
    body: JSON.stringify({ storyId: "s1", takenDown: true }),
  }), state, env, memoryStore(state));
  assert.equal((await post.json()).configVersion, 2);
  const latest = await (await get("/api/latest")).json();
  assert.equal(latest.stories.length, 1); // takedown কার্যকর
});

test("config: BBC/DW নেই, যাচাইহীন sitemap বন্ধ ও url null/TODO", () => {
  assert.ok(!SOURCES.some((s) => /bbc|dw/i.test(s.id)));
  for (const id of ["samakal", "ittefaq"]) {
    const s = SOURCES.find((x) => x.id === id);
    assert.equal(s.url, null);
    assert.equal(s.enabled, false);
  }
  assert.equal(SOURCES.find((s) => s.id === "banglanews24").enabled, false);
});

test("app-update: default manifest-এ বানানো update নেই; config-এ ingestion সময়", async () => {
  const state = emptyState();
  const get = async (path) =>
    (await handleRequest(new Request("http://x" + path), state, {}, memoryStore(state))).json();

  const manifest = await get("/api/app-update");
  assert.deepEqual(
    { versionCode: manifest.versionCode, versionName: manifest.versionName,
      apkUrl: manifest.apkUrl, notes: manifest.notes, mandatory: manifest.mandatory },
    { versionCode: 5, versionName: "1.3.0", apkUrl: null, notes: "", mandatory: false }
  );
  assert.equal(manifest.configVersion, 1);

  // ingestion এখনো হয়নি -> null (বানানো সময় নয়)
  let config = await get("/api/config");
  assert.equal(config.lastIngestionAt, null);
  assert.equal(config.lastIngestionAttemptAt, null);
  assert.equal(config.appUpdate.apkUrl, null);

  // health থেকে সর্বশেষ সফল ingestion-ই lastIngestionAt
  state.health = {
    prothomalo: { lastSuccessAt: "2026-12-29T09:00:00+06:00", lastAttemptAt: "2026-12-29T09:00:00+06:00" },
    jugantor: { lastSuccessAt: "2026-12-29T09:15:00+06:00", lastAttemptAt: "2026-12-29T09:30:00+06:00" },
    risingbd: { lastSuccessAt: null, lastAttemptAt: "2026-12-29T09:45:00+06:00" },
  };
  config = await get("/api/config");
  assert.equal(config.lastIngestionAt, "2026-12-29T09:15:00+06:00");
  assert.equal(config.lastIngestionAttemptAt, "2026-12-29T09:45:00+06:00");
});

test("app-update admin: token সুরক্ষা, প্রকাশে configVersion বাড়ে, ভুল manifest বাতিল", async () => {
  const state = emptyState();
  const env = { ADMIN_TOKEN: "test-token" };
  const post = (body, token = "test-token") => handleRequest(new Request("http://x/api/admin/app-update", {
    method: "POST",
    headers: { authorization: `Bearer ${token}`, "content-type": "application/json" },
    body: JSON.stringify(body),
  }), state, env, memoryStore(state));
  const get = async (path) =>
    (await handleRequest(new Request("http://x" + path), state, env, memoryStore(state))).json();

  assert.equal((await post({ versionCode: 2 }, "wrong")).status, 401);
  assert.equal(state.configVersion, 1);

  // ভুল manifest: http URL / apkUrl ছাড়া mandatory / ভগ্নাংশ versionCode — কিছুই বদলায় না
  for (const [body, error] of [
    [{ versionCode: 6, versionName: "1.4.0", apkUrl: "http://example.com/app.apk" }, "apk-url-must-be-https"],
    [{ mandatory: true }, "mandatory-requires-apk-url"],
    [{ versionCode: 1.5 }, "bad-version-code"],
    [{ versionName: "  " }, "bad-version-name"],
  ]) {
    const res = await post(body);
    assert.equal(res.status, 400);
    assert.equal((await res.json()).error, error);
  }
  assert.equal(state.configVersion, 1);
  assert.equal((await get("/api/app-update")).apkUrl, null);

  // আসল প্রকাশ: version বাড়িয়ে https apkUrl — configVersion বাড়ে, config sync-এও দেখা যায়
  const ok = await post({ versionCode: 6, versionName: "1.4.0",
    apkUrl: "https://example.com/khoborpata-1.4.0.apk", notes: "নতুন সংস্করণ", mandatory: false });
  assert.equal(ok.status, 200);
  assert.equal((await ok.json()).configVersion, 2);
  const manifest = await get("/api/app-update");
  assert.equal(manifest.versionCode, 6);
  assert.equal(manifest.versionName, "1.4.0");
  assert.equal(manifest.apkUrl, "https://example.com/khoborpata-1.4.0.apk");
  assert.equal(manifest.configVersion, 2);
  const config = await get("/api/config");
  assert.equal(config.configVersion, 2);
  assert.deepEqual(config.appUpdate, { versionCode: 6, versionName: "1.4.0",
    apkUrl: "https://example.com/khoborpata-1.4.0.apk", notes: "নতুন সংস্করণ", mandatory: false });

  // partial বদল: শুধু notes; বাকি থাকে
  await post({ notes: "হালনাগাদ নোট" });
  assert.equal((await get("/api/app-update")).notes, "হালনাগাদ নোট");
  assert.equal((await get("/api/app-update")).versionCode, 6);

  // update বন্ধ: apkUrl null + mandatory false একসঙ্গে
  await post({ apkUrl: null, mandatory: false });
  assert.equal((await get("/api/app-update")).apkUrl, null);
});

test("app-update D1: meta 'app_update'-এ সংরক্ষণ ও ফেরত পড়া (fake D1)", async () => {
  const manifest = { versionCode: 6, versionName: "1.4.0",
    apkUrl: "https://example.com/khoborpata-1.4.0.apk", notes: "", mandatory: true };
  let batched = null;
  const fakeDb = {
    prepare(sql) {
      return { sql, args: [],
        bind(...args) { this.args = args; return this; },
        async all() {
          if (sql.includes("FROM meta"))
            return { results: [
              { key: "config_version", value: "7" },
              { key: "app_update", value: JSON.stringify(manifest) },
            ] };
          return { results: [] };
        } };
    },
    async batch(stmts) { batched = stmts; },
  };

  const loaded = await loadStateFromD1(fakeDb);
  assert.equal(loaded.configVersion, 7);
  assert.deepEqual(loaded.appUpdate, manifest);

  loaded.configVersion = 8;
  await d1Store(fakeDb).persist(loaded, { type: "app-update", appUpdate: loaded.appUpdate });
  const stmt = batched.find((s) => s.sql.includes("'app_update'"));
  assert.ok(stmt, "app_update meta upsert থাকবে");
  assert.deepEqual(JSON.parse(stmt.args[0]), manifest);
  assert.ok(batched.some((s) => s.sql.includes("'config_version'") && s.args[0] === "8"));
});
