// Audit v1.3.0 backend ঠিকগুলোর test: #৪ XSS, #৬+#৩১ বিভাগ, #৫ জেলা,
// #৩২ অনুচ্ছেদ/caption, #৩০ shard, #২৯ ETag/হালকা route, #৩৪ admin
// মোছা endpoint + constant-time token, #৯ version, #২ latest filter।
import { test } from "node:test";
import assert from "node:assert/strict";
import { readFileSync } from "node:fs";
import { ADMIN_HTML } from "../src/admin-page.js";
import { constantTimeEqual, handleRequest, isLightRequest } from "../src/app.js";
import { DEFAULT_APP_UPDATE, DISTRICTS, SOURCES } from "../src/config.js";
import { DISTRICT_SLUGS, UPAZILA_TO_DISTRICT } from "../src/districts.js";
import { currentShard, shardSources, sourceShard } from "../src/ingest.js";
import {
  detectDistrict, mapCategory, normalizeItem, stripCaptions,
  truncateParagraphs,
} from "../src/normalize.js";
import { emptyState, memoryStore } from "../src/store.js";

const mkStory = (id, extra = {}) => ({
  id, sourceId: "prothomalo", sourceName: "প্রথম আলো", title: `খবর ${id}`,
  summary: "সংক্ষেপ", imageUrl: null, url: `https://e.com/${id}`,
  publishedAt: "2026-12-29T08:00:00+06:00", category: "national",
  district: null, own: false, bodyText: null, rawCategory: "", ...extra,
});

// ---------- #৪ Admin XSS ----------
test("#৪ admin পাতা: innerHTML নেই, token sessionStorage-এ নয়, script parse হয়", () => {
  assert.ok(!ADMIN_HTML.includes("innerHTML"), "feed মান innerHTML-এ বসবে না");
  assert.ok(!ADMIN_HTML.includes("sessionStorage.setItem"));
  assert.ok(!ADMIN_HTML.includes("sessionStorage.getItem"));
  assert.ok(!ADMIN_HTML.includes("localStorage"));
  assert.match(ADMIN_HTML, /textContent/);
  assert.match(ADMIN_HTML, /let adminToken=""/); // শুধু memory
  const script = ADMIN_HTML.match(/<script>([\s\S]*)<\/script>/)[1];
  assert.doesNotThrow(() => new Function(script));
});

// ---------- #৬ + #৩১ বিভাগ ----------
test("#৬ শিরোনামের শক্তিশালী trade শব্দ raw category-র আগে জেতে", () => {
  assert.equal(
    mapCategory(["জাতীয়"], "https://e.com/national/1", "চট্টগ্রাম বন্দরে কন্টেইনার জট"),
    "trade-customs");
  assert.equal(
    mapCategory(["অর্থনীতি"], "https://e.com/economy/1", "কাস্টমসে আটকা পণ্য ছাড় পেল"),
    "trade-customs");
  assert.equal(
    mapCategory(["sports"], "https://e.com/sports/1", "আমদানি শুল্ক বাড়লো"),
    "trade-customs");
  for (const title of ["রপ্তানিতে রেকর্ড আয়", "শুল্কের হার বদলালো", "আমদানিতে ধস"])
    assert.equal(mapCategory(["জাতীয়"], "https://e.com/x", title), "trade-customs", title);
});

test("#৩১ substring ভুল নয়: দলিল/গান্ধী/important/বন্দরনগরী, ছোট শব্দে ওজন", () => {
  assert.notEqual(mapCategory([], "https://e.com/x", "জমির দলিল জালিয়াতি ধরা পড়লো"), "politics");
  assert.notEqual(mapCategory([], "https://e.com/x", "গান্ধী জয়ন্তীতে অনুষ্ঠান"), "entertainment");
  assert.notEqual(mapCategory([], "https://e.com/x", "Important meeting held today"), "trade-customs");
  assert.notEqual(mapCategory([], "https://e.com/x", "বন্দরনগরীতে আগুনে পুড়লো দোকান"), "trade-customs");
  // একা "টাকা" অর্থনীতি নয়; নির্দিষ্ট শব্দ থাকলে অর্থনীতি
  assert.notEqual(mapCategory([], "https://e.com/x", "জরিমানা ৫০০ টাকা ধার্য হলো"), "economy");
  assert.equal(mapCategory([], "https://e.com/x", "শেয়ারবাজারে টাকার লেনদেন বেড়েছে"), "economy");
  // হুবহু ছোট শব্দ চলবে
  assert.equal(mapCategory([], "https://e.com/x", "নতুন গান প্রকাশ পেল"), "entertainment");
  assert.equal(mapCategory([], "https://e.com/x", "দলের সভায় সিদ্ধান্ত হলো"), "politics");
  // নির্দিষ্ট শিরোনাম-শব্দ সাধারণ raw "জাতীয়"-কে হারায়
  assert.equal(mapCategory(["জাতীয়"], "https://e.com/bangladesh/1", "ক্রিকেটে জয় পেল বাংলাদেশ"), "sports");
  // URL path-এর English বিভাগ ও মন্ত্রী-যুক্ত শব্দ
  assert.equal(mapCategory([], "https://e.com/islam/1", "আজকের নামাজের সময়সূচি"), "religion");
  assert.equal(mapCategory([], "https://e.com/x", "রমজানে মজুত রয়েছে: বাণিজ্যমন্ত্রী"), "economy");
  // নিজের সাইটের fallback বিভাগ
  const ownItem = (title) => ({ title, url: "https://e.com/own", categories: [],
    summaryRaw: "", bodyRaw: "<p>লেখা</p>", publishedRaw: "2026-12-29T08:00:00+06:00" });
  assert.equal(normalizeItem(ownItem("কেপলারের গ্রহের সূত্র"),
    { id: "pratnalap", name: "প্রত্নালাপ", own: true }).category, "history-feature");
  assert.equal(normalizeItem(ownItem("বন্দরে জাহাজ ভিড়েছে"),
    { id: "amdaniroptani", name: "আমদানি রপ্তানি", own: true }).category, "trade-customs");
});

// ---------- #৫ জেলা ----------
test("#৫ উপজেলা থেকে জেলা (নোয়াখালী/পটুয়াখালীসহ), অভিধান পরিষ্কার", () => {
  assert.equal(detectDistrict("বেগমগঞ্জে সড়ক দুর্ঘটনায় নিহত ২"), "নোয়াখালী");
  assert.equal(detectDistrict("মাইজদীতে নতুন হাসপাতাল উদ্বোধন"), "নোয়াখালী");
  assert.equal(detectDistrict("হাতিয়ায় ঘূর্ণিঝড়ের প্রস্তুতি"), "নোয়াখালী");
  assert.equal(detectDistrict("কলাপাড়ায় নদীভাঙন তীব্র"), "পটুয়াখালী");
  assert.equal(detectDistrict("কুয়াকাটায় পর্যটকের ভিড়"), "পটুয়াখালী");
  assert.equal(detectDistrict("সাভারে কারখানায় আগুন"), "ঢাকা");
  assert.equal(detectDistrict("টেকনাফে অভিযান চলছে"), "কক্সবাজার");
  assert.equal(detectDistrict("শ্রীমঙ্গলে চা বাগানে ধর্মঘট"), "মৌলভীবাজার");
  // অভিধান: যথেষ্ট বড়, সব মান আসল জেলা, দ্ব্যর্থক নাম বাদ
  assert.ok(Object.keys(UPAZILA_TO_DISTRICT).length >= 250,
    `উপজেলা অভিধান ${Object.keys(UPAZILA_TO_DISTRICT).length}টি`);
  for (const d of Object.values(UPAZILA_TO_DISTRICT))
    assert.ok(DISTRICTS.includes(d), `অজানা জেলা: ${d}`);
  for (const ambiguous of ["কোম্পানীগঞ্জ", "কালীগঞ্জ", "শিবগঞ্জ", "ফুলবাড়ী",
    "পীরগঞ্জ", "বন্দর", "ভাঙ্গা", "তালা", "বিরল"])
    assert.ok(!(ambiguous in UPAZILA_TO_DISTRICT), `${ambiguous} দ্ব্যর্থক — থাকবে না`);
  // সব ৬৪ জেলার English slug আছে
  assert.equal(new Set(Object.values(DISTRICT_SLUGS)).size, 64);
});

test("#৫ URL path-এ জেলা, বানান একরূপ রাঙ্গামাটি, শিরোনাম summary-র আগে", () => {
  assert.equal(
    detectDistrict("শিরোনামে জেলার নাম নেই", "", "https://e.com/noakhali/news/1"),
    "নোয়াখালী");
  assert.equal(
    detectDistrict("শিরোনামে জেলার নাম নেই", "", "https://e.com/district/patuakhali/9"),
    "পটুয়াখালী");
  assert.equal(
    detectDistrict("শিরোনামে জেলার নাম নেই", "",
      "https://e.com/" + encodeURIComponent("নোয়াখালী") + "/1"),
    "নোয়াখালী");
  assert.equal(detectDistrict("রাঙামাটিতে পাহাড় ধস"), "রাঙ্গামাটি");
  assert.ok(DISTRICTS.includes("রাঙ্গামাটি") && !DISTRICTS.includes("রাঙামাটি"));
  // শিরোনামের জেলা summary-র অন্য জেলার উল্লেখে বদলায় না
  assert.equal(
    detectDistrict("নোয়াখালীতে বৃষ্টি", "ঢাকায় পাঠানো হয়েছে ত্রাণ"),
    "নোয়াখালী");
});

// ---------- #৩২ অনুচ্ছেদ + caption ----------
test("#৩২ নিজের body-তে অনুচ্ছেদ থাকে, caption/credit বাদ, summary-তেও", () => {
  const item = {
    title: "পরীক্ষামূলক শিরোনাম", url: "https://e.com/1",
    publishedRaw: "2026-12-29T08:00:00+06:00", categories: [],
    summaryRaw: "<p>ডানদিকের ছবি: মসজিদটি (ছবি: সংগৃহীত)। মূল সংক্ষেপ এখানে লেখা আছে।</p>",
    bodyRaw: "<p>পরীক্ষামূলক শিরোনাম</p>" +
      "<p>ডানদিকের ছবি: মসজিদটি (ছবি: কারো নাম, Wikimedia Commons)</p>" +
      "<p>প্রথম অনুচ্ছেদের লেখা এখানে।</p><p>দ্বিতীয় অনুচ্ছেদ আলাদা থাকবে।</p>" +
      "<p>ছবি: সংগৃহীত</p><p>তৃতীয় অনুচ্ছেদ শেষে।</p>",
  };
  const s = normalizeItem(item, { id: "own1", name: "Own", own: true });
  assert.equal(s.bodyText,
    "প্রথম অনুচ্ছেদের লেখা এখানে।\n\nদ্বিতীয় অনুচ্ছেদ আলাদা থাকবে।\n\nতৃতীয় অনুচ্ছেদ শেষে।");
  assert.ok(!s.summary.includes("ছবি:"), s.summary);
  assert.match(s.summary, /মূল সংক্ষেপ/);
  // আসল বাক্যে "ছবি" থাকলে বাদ নয়
  assert.equal(stripCaptions("ছবিটি ভাইরাল হয়েছে। সবাই দেখেছে।"),
    "ছবিটি ভাইরাল হয়েছে। সবাই দেখেছে।");
  // লম্বা body কাটলেও অনুচ্ছেদের ফাঁক থাকে, সীমা ছাড়ায় না
  const long = Array.from({ length: 60 },
    (_, i) => `অনুচ্ছেদ ${i + 1} এর লেখা বেশ লম্বা করে লেখা হলো।`).join("\n\n");
  const cut = truncateParagraphs(long, 500);
  assert.ok(cut.length <= 500 && cut.includes("\n\n"));
});

// ---------- #৩০ shard ----------
test("#৩০ shard ঘূর্ণন সমান ও source id hash-এ স্থির", () => {
  const base = new Date("2026-12-29T00:00:00Z").getTime();
  const seq = Array.from({ length: 12 },
    (_, i) => currentShard(new Date(base + i * 15 * 60_000)));
  for (const shard of [0, 1, 2])
    assert.equal(seq.filter((x) => x === shard).length, 4, `shard ${shard} সমান ঘুরবে`);
  const enabled = SOURCES.filter((s) => s.enabled && s.url);
  const all = [0, 1, 2].flatMap((i) => shardSources(enabled, i).map((s) => s.id));
  assert.deepEqual([...all].sort(), enabled.map((s) => s.id).sort(),
    "প্রতিটি source ঠিক এক shard-এ");
  // ক্রম বদলালে / একটা source বন্ধ হলেও বাকিদের shard বদলায় না
  const reversed = [...enabled].reverse();
  for (let i = 0; i < 3; i++)
    assert.deepEqual(
      shardSources(reversed, i).map((s) => s.id).sort(),
      shardSources(enabled, i).map((s) => s.id).sort());
  const withoutOne = enabled.filter((s) => s.id !== enabled[0].id);
  for (const s of withoutOne)
    assert.equal(sourceShard(s.id), sourceShard(s.id));
  for (let i = 0; i < 3; i++)
    assert.deepEqual(
      shardSources(withoutOne, i).map((s) => s.id).sort(),
      shardSources(enabled, i).map((s) => s.id)
        .filter((id) => id !== enabled[0].id).sort());
});

// ---------- #২৯ ETag + হালকা route ----------
test("#২৯ ETag If-None-Match-এ 304; বদলালে 200", async () => {
  const state = emptyState();
  state.stories = [mkStory("s1")];
  const get = (path, headers = {}) =>
    handleRequest(new Request("http://x" + path, { headers }),
      state, {}, memoryStore(state));
  for (const path of ["/api/config", "/api/app-update", "/api/home",
    "/api/latest", "/api/sources"]) {
    const first = await get(path);
    assert.equal(first.status, 200, path);
    const etag = first.headers.get("etag");
    assert.ok(etag, `${path}-এ ETag থাকবে`);
    await first.text();
    const second = await get(path, { "if-none-match": etag });
    assert.equal(second.status, 304, `${path} If-None-Match-এ 304`);
    assert.equal(await second.text(), "");
    const weak = await get(path, { "if-none-match": `W/${etag}` });
    assert.equal(weak.status, 304, `${path} weak ETag-ও মানবে`);
    const miss = await get(path, { "if-none-match": '"nope"' });
    assert.equal(miss.status, 200, path);
    await miss.text();
  }
  // বিষয়বস্তু বদলালে পুরোনো ETag-এ 304 নয়
  const before = await get("/api/latest");
  const oldEtag = before.headers.get("etag");
  await before.text();
  state.stories = [mkStory("s2"), mkStory("s1")];
  const after = await get("/api/latest", { "if-none-match": oldEtag });
  assert.equal(after.status, 200);
  await after.text();
});

test("#২৯ /admin ও 404 state ছাড়াই (ভারী load নয়)", async () => {
  const light = async (path, method = "GET") =>
    handleRequest(new Request("http://x" + path, { method }), null, {});
  assert.equal((await light("/admin")).status, 200);
  assert.match(await (await light("/admin")).text(), /খবরপাতা Admin/);
  assert.equal((await light("/no-such-route")).status, 404);
  assert.equal((await light("/api/categories/unknown-cat")).status, 404);
  assert.equal((await light("/api/search")).status, 400);
  assert.equal((await light("/api/home", "POST")).status, 404);
  assert.ok(isLightRequest(new Request("http://x/admin")));
  assert.ok(isLightRequest(new Request("http://x/whatever")));
  assert.ok(!isLightRequest(new Request("http://x/api/home")));
  assert.ok(!isLightRequest(new Request("http://x/api/admin/state")));
  assert.ok(!isLightRequest(new Request("http://x/api/categories/sports")));
});

// ---------- #৩৪ admin মোছা + constant-time ----------
test("#৩৪ breaking pin মোছা ও category mapping মোছা endpoint", async () => {
  const state = emptyState();
  state.stories = [
    mkStory("s1", { rawCategory: "অদ্ভুত-বিভাগ", category: "sports" }),
    mkStory("s2"),
  ];
  state.breakingPinId = "s1";
  state.categoryMappings = { "অদ্ভুত-বিভাগ": "sports" };
  const env = { ADMIN_TOKEN: "test-token" };
  const call = (path, method, body) => handleRequest(
    new Request("http://x" + path, {
      method,
      headers: { authorization: "Bearer test-token", "content-type": "application/json" },
      body: body === undefined ? undefined : JSON.stringify(body),
    }), state, env, memoryStore(state));

  // pin মোছা: DELETE
  let res = await call("/api/admin/breaking", "DELETE");
  assert.equal(res.status, 200);
  assert.equal((await res.json()).breakingPinId, null);
  assert.equal(state.breakingPinId, null);
  const versionAfterClear = state.configVersion;
  // আবার মোছা: idempotent, version বাড়ে না
  res = await call("/api/admin/breaking", "DELETE");
  assert.equal(res.status, 200);
  assert.equal(state.configVersion, versionAfterClear);

  // mapping মোছা: DELETE {raw} — খবর আবার স্বাভাবিক নিয়মে বিভাগ পায়
  res = await call("/api/admin/category-mapping", "DELETE", { raw: "অদ্ভুত-বিভাগ" });
  assert.equal(res.status, 200);
  const data = await res.json();
  assert.deepEqual(data.categoryMappings, {});
  assert.equal(state.stories[0].category, "national");
  assert.ok(data.storiesRecategorized >= 1);
  // নেই এমন mapping মোছা: 404
  res = await call("/api/admin/category-mapping", "DELETE", { raw: "অদ্ভুত-বিভাগ" });
  assert.equal(res.status, 404);
  // POST …/delete পথও চলে
  state.categoryMappings = { x: "sports" };
  res = await call("/api/admin/category-mapping/delete", "POST", { raw: "x" });
  assert.equal(res.status, 200);
  assert.deepEqual(state.categoryMappings, {});
});

test("#৩৪ token constant-time তুলনা: ভুল token সব আকারেই 401", async () => {
  assert.ok(constantTimeEqual("abc", "abc"));
  assert.ok(!constantTimeEqual("abc", "abd"));
  assert.ok(!constantTimeEqual("abc", "abcd"));
  assert.ok(!constantTimeEqual("", "abc"));
  assert.ok(!constantTimeEqual("abc", ""));
  const state = emptyState();
  const env = { ADMIN_TOKEN: "test-token" };
  for (const token of ["test-tokem", "x", "test-token-extra", ""]) {
    const res = await handleRequest(new Request("http://x/api/admin/state", {
      headers: { authorization: `Bearer ${token}` },
    }), state, env, memoryStore(state));
    assert.equal(res.status, 401, `token "${token}"`);
  }
});

// ---------- #২ latest filter ----------
test("#২ /api/latest district+category+source filter, limit সর্বোচ্চ ১০০", async () => {
  const state = emptyState();
  state.stories = [
    mkStory("a", { district: "নোয়াখালী", category: "trade-customs" }),
    mkStory("b", { district: "নোয়াখালী", category: "national" }),
    mkStory("c", { district: "রাঙ্গামাটি", category: "trade-customs", sourceId: "jugantor" }),
    ...Array.from({ length: 150 }, (_, i) => mkStory(`bulk${i}`)),
  ];
  const get = async (path) =>
    (await handleRequest(new Request("http://x" + path),
      state, {}, memoryStore(state))).json();
  let data = await get("/api/latest?district=" + encodeURIComponent("নোয়াখালী"));
  assert.deepEqual(data.stories.map((s) => s.id), ["a", "b"]);
  assert.equal(data.total, 2);
  data = await get("/api/latest?category=trade-customs");
  assert.deepEqual(data.stories.map((s) => s.id), ["a", "c"]);
  data = await get("/api/latest?district=" + encodeURIComponent("নোয়াখালী") +
    "&category=trade-customs");
  assert.deepEqual(data.stories.map((s) => s.id), ["a"]);
  // বানান-ভিন্নতা পাঠালেও একরূপ জেলা মেলে
  data = await get("/api/latest?district=" + encodeURIComponent("রাঙামাটি"));
  assert.deepEqual(data.stories.map((s) => s.id), ["c"]);
  data = await get("/api/latest?limit=500");
  assert.equal(data.stories.length, 100);
  assert.equal(data.total, 153);
  const bad = await handleRequest(
    new Request("http://x/api/latest?category=nope"),
    state, {}, memoryStore(state));
  assert.equal(bad.status, 404);
});

// ---------- #৯ version ----------
test("#৯ backend v1.5.0; default manifest প্রকাশিত অ্যাপ v1.3.0/code 5", () => {
  // Manifest default = শেষ প্রকাশিত অ্যাপ; নতুন APK প্রকাশের সময়
  // admin API দিয়ে আসল versionCode/apkUrl বসবে (বানানো update নয়)
  assert.equal(DEFAULT_APP_UPDATE.versionCode, 5);
  assert.equal(DEFAULT_APP_UPDATE.versionName, "1.3.0");
  assert.equal(DEFAULT_APP_UPDATE.apkUrl, null);
  const readme = readFileSync(new URL("../README.md", import.meta.url), "utf8");
  assert.ok(!readme.includes("Deploy এখনো হয়নি"));
  assert.ok(!readme.includes("0.1.0-mvp"));
  assert.match(readme, /Backend \(v1\.5\.0\)/);
  const pkg = JSON.parse(readFileSync(new URL("../package.json", import.meta.url), "utf8"));
  assert.equal(pkg.version, "1.5.0");
});
