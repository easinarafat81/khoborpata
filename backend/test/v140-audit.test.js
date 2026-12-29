// Audit v1.4.0 backend ঠিকগুলোর test: #৩৩ cluster স্থির id/centroid/
// stemmer, #৩৪ admin UI/rate limit/CORS, #৪২ pagination/search fold/
// health/limited/USER_AGENT/seed তারিখ, #১৮/#২২ home health+count,
// আর নতুন পূর্ণ audit-এ পাওয়া সমস্যা।
import { test } from "node:test";
import assert from "node:assert/strict";
import { readFileSync } from "node:fs";
import { ADMIN_HTML } from "../src/admin-page.js";
import {
  createAdminRateLimiter, foldSearchText, handleRequest, sourceHealthView,
} from "../src/app.js";
import { USER_AGENT } from "../src/config.js";
import { ingestSource } from "../src/ingest.js";
import {
  buildClusters, clusterComparison, compareStoriesDesc, mapCategory,
  normalizeItem, toDhakaISO,
} from "../src/normalize.js";
import { emptyState, memoryStore, saveIngestionToD1 } from "../src/store.js";
import { summarizeText } from "../src/summary.js";

const mk = (id, sourceId, title, t = "2026-12-29T08:00:00+06:00", extra = {}) => ({
  id, sourceId, sourceName: sourceId, title, summary: "সংক্ষেপ", imageUrl: null,
  url: `https://e.com/${id}`, publishedAt: t, category: "national",
  district: null, own: false, bodyText: null, rawCategory: "", ...extra,
});
const get = (state, path, env = {}, headers = {}) =>
  handleRequest(new Request("http://x" + path, { headers }), state, env, memoryStore(state));

// ---------- #৩৩ cluster ----------
test("#৩৩ cluster id স্থির: সদস্য যোগ/বাদ হলেও একই id (প্রথম story-ভিত্তিক)", () => {
  const a = mk("a1", "prothomalo", "কুয়াশায় ফেরি বন্ধ দৌলতদিয়ায়", "2026-12-29T07:00:00+06:00");
  const b = mk("b1", "jagonews24", "ঘন কুয়াশায় দৌলতদিয়া-পাটুরিয়ায় ফেরি বন্ধ", "2026-12-29T07:30:00+06:00");
  const d = mk("d1", "jugantor", "দৌলতদিয়ায় কুয়াশার কারণে ফেরি চলাচল বন্ধ", "2026-12-29T08:00:00+06:00");
  const two = buildClusters([a, b]);
  assert.equal(two.length, 1);
  const three = buildClusters([a, b, d]);
  assert.equal(three.length, 1);
  assert.equal(three[0].storyIds.length, 3);
  assert.equal(three[0].id, two[0].id, "সদস্য বাড়লে id বদলাবে না");
  const withoutB = buildClusters([a, d]);
  assert.equal(withoutB.length, 1);
  assert.equal(withoutB[0].id, two[0].id, "মাঝের সদস্য বাদ গেলেও id এক");
  assert.equal(three[0].title, a.title);
});

test("#৩৩ centroid মিল: শৃঙ্খলে (A~B, B~C) আলাদা ঘটনা C ঢোকে না", () => {
  const a = mk("a1", "prothomalo", "কুয়াশায় ফেরি বন্ধ দৌলতদিয়ায়", "2026-12-29T07:00:00+06:00");
  const b = mk("b1", "jagonews24", "কুয়াশায় ফেরি বন্ধ, যানবাহনের সারি ঘাটে", "2026-12-29T07:30:00+06:00");
  // C শুধু B-র সঙ্গে মেলে (ঘাট/যানবাহন/সারি), A-র ঘটনার সঙ্গে নয়
  const c = mk("c1", "jugantor", "ঘাটে যানবাহনের সারি, যাত্রীদের ভোগান্তি চরমে", "2026-12-29T08:00:00+06:00");
  const clusters = buildClusters([a, b, c]);
  assert.equal(clusters.length, 1);
  assert.deepEqual([...clusters[0].storyIds].sort(), ["a1", "b1"]);
});

test("#৩৩ তুলনায় stemmer: ছাড়াবে/ছাড়াতে মিল, পার্থক্য নয়", () => {
  const s1 = mk("s1", "prothomalo", "কাস্টমসে আটকা পণ্য ছাড়াবে কর্তৃপক্ষ");
  const s2 = mk("s2", "jagonews24", "আটকা পণ্য ছাড়াতে কাস্টমসের নির্দেশ");
  const byId = new Map([[s1.id, s1], [s2.id, s2]]);
  const cmp = clusterComparison(
    { id: "c_x", title: s1.title, storyIds: ["s1", "s2"],
      firstAt: s1.publishedAt, latestAt: s2.publishedAt }, byId);
  assert.ok(cmp.commonWords.includes("ছাড়"), `commonWords: ${cmp.commonWords}`);
  for (const t of cmp.timeline)
    assert.ok(!t.uniqueWords.some((w) => w.startsWith("ছাড়")),
      `uniqueWords-এ ছাড় রূপভেদ থাকবে না: ${t.uniqueWords}`);
});

// ---------- #৩৪ admin ----------
test("#৩৪ admin UI সম্পূর্ণ: app-update/AI toggle/regenerate/pin/mapping মোছা", () => {
  for (const id of ["updatePublish", "updateClear", "updCode", "updName",
    "updUrl", "updNotes", "updMandatory", "aiToggle", "summaryAll",
    "clusters", "breaking", "mappings"])
    assert.ok(ADMIN_HTML.includes(`id="${id}"`), `admin UI-তে ${id} থাকবে`);
  for (const action of ["summaryStory", "summaryCluster", "pinClear", "mapDelete"])
    assert.ok(ADMIN_HTML.includes(action), `admin UI-তে ${action} action থাকবে`);
  assert.ok(!ADMIN_HTML.includes("innerHTML"));
  const script = ADMIN_HTML.match(/<script>([\s\S]*)<\/script>/)[1];
  assert.doesNotThrow(() => new Function(script));
});

test("#৩৪ admin rate limit: ১০ ভুল token-এর পর 429, সফল হলে হিসাব মুছে", async () => {
  const state = emptyState();
  const env = { ADMIN_TOKEN: "test-token", __adminRateLimiter: createAdminRateLimiter() };
  const call = (token, ip = "1.2.3.4") => handleRequest(new Request("http://x/api/admin/state", {
    headers: { authorization: `Bearer ${token}`, "cf-connecting-ip": ip },
  }), state, env, memoryStore(state));
  for (let i = 0; i < 10; i++) assert.equal((await call("wrong")).status, 401);
  const blocked = await call("test-token"); // ঠিক token হলেও সীমা শেষ
  assert.equal(blocked.status, 429);
  assert.ok(Number(blocked.headers.get("retry-after")) > 0);
  assert.equal((await blocked.json()).error, "rate-limited");
  // অন্য IP আটকায় না; সফল login-এ ভুলের হিসাব মুছে যায়
  assert.equal((await call("test-token", "5.6.7.8")).status, 200);
  for (let i = 0; i < 9; i++) assert.equal((await call("wrong", "5.6.7.8")).status, 401);
  assert.equal((await call("test-token", "5.6.7.8")).status, 200);
  for (let i = 0; i < 9; i++) assert.equal((await call("wrong", "5.6.7.8")).status, 401);
  assert.equal((await call("test-token", "5.6.7.8")).status, 200);
});

test("#৩৪ CORS: admin route-এ * নয়, public পড়ায় * থাকে", async () => {
  const state = emptyState();
  const env = { ADMIN_TOKEN: "test-token", __adminRateLimiter: createAdminRateLimiter() };
  const pub = await get(state, "/api/home", env);
  assert.equal(pub.headers.get("access-control-allow-origin"), "*");
  const admin = await handleRequest(new Request("http://x/api/admin/state", {
    headers: { authorization: "Bearer test-token" },
  }), state, env, memoryStore(state));
  assert.equal(admin.status, 200);
  assert.equal(admin.headers.get("access-control-allow-origin"), null);
  assert.equal(admin.headers.get("cache-control"), "no-store");
  const preflightAdmin = await handleRequest(
    new Request("http://x/api/admin/state", { method: "OPTIONS" }),
    state, env, memoryStore(state));
  assert.equal(preflightAdmin.status, 403);
  assert.equal(preflightAdmin.headers.get("access-control-allow-origin"), null);
  const preflightPublic = await handleRequest(
    new Request("http://x/api/home", { method: "OPTIONS" }),
    state, env, memoryStore(state));
  assert.equal(preflightPublic.headers.get("access-control-allow-origin"), "*");
});

test("#৩৪ admin যাচাই: boolean ছাড়া বদল নয়, বড় body 413, state-এ proof নেই", async () => {
  const state = emptyState();
  state.stories = [mk("s1", "prothomalo", "খবর")];
  const env = { ADMIN_TOKEN: "test-token", __adminRateLimiter: createAdminRateLimiter() };
  const post = (path, body) => handleRequest(new Request("http://x" + path, {
    method: "POST",
    headers: { authorization: "Bearer test-token", "content-type": "application/json" },
    body: typeof body === "string" ? body : JSON.stringify(body),
  }), state, env, memoryStore(state));
  assert.equal((await post("/api/admin/sources/prothomalo", {})).status, 400);
  assert.equal(state.sources.find((s) => s.id === "prothomalo").enabled, true);
  assert.equal((await post("/api/admin/ai-summary", {})).status, 400);
  assert.equal((await post("/api/admin/takedown", { storyId: "s1" })).status, 400);
  assert.equal((await post("/api/admin/push", { title: "x".repeat(201) })).status, 400);
  assert.equal((await post("/api/admin/push", "x".repeat(70_000))).status, 413);
  const adminState = await (await handleRequest(new Request("http://x/api/admin/state", {
    headers: { authorization: "Bearer test-token" },
  }), state, env, memoryStore(state))).json();
  assert.ok(!JSON.stringify(adminState.sources).includes("proof"));
  assert.ok(Array.isArray(adminState.clusters));
  assert.equal(typeof adminState.aiBindingPresent, "boolean");
  assert.ok(adminState.sources.every((s) => s.health && s.health.status));
});

// ---------- #৪২ pagination / search ----------
test("#৪২ pagination cursor: latest/categories/search-এ পাতা হাঁটা, dup/বাদ নয়", async () => {
  const state = emptyState();
  state.stories = Array.from({ length: 25 }, (_, i) => mk(
    `s${String(i).padStart(2, "0")}`, "prothomalo", `ফেরি খবর ${i}`,
    `2026-12-29T${String(23 - Math.floor(i / 3)).padStart(2, "0")}:${String(59 - (i % 3) * 10).padStart(2, "0")}:00+06:00`,
    { category: i % 2 ? "sports" : "national" }));
  for (const base of ["/api/latest?limit=10", "/api/search?q=" +
      encodeURIComponent("ফেরি") + "&limit=10"]) {
    const seen = [];
    let path = base, pages = 0;
    while (path && pages < 6) {
      const data = await (await get(state, path)).json();
      assert.equal(data.total, 25);
      seen.push(...data.stories.map((s) => s.id));
      path = data.nextCursor
        ? `${base}&before=${encodeURIComponent(data.nextCursor)}` : null;
      pages++;
    }
    assert.equal(seen.length, 25, base);
    assert.equal(new Set(seen).size, 25, `dup নেই: ${base}`);
  }
  const cat = await (await get(state, "/api/categories/sports?limit=5")).json();
  assert.equal(cat.total, 12);
  assert.equal(cat.category.count, 12);
  assert.ok(cat.nextCursor);
  const cat2 = await (await get(state,
    `/api/categories/sports?limit=5&before=${encodeURIComponent(cat.nextCursor)}`)).json();
  assert.equal(cat2.offset, 5);
  assert.ok(!cat2.stories.some((s) => cat.stories.some((x) => x.id === s.id)));
  // offset-ও চলে; ভুল cursor/offset 400
  const off = await (await get(state, "/api/latest?limit=5&offset=20")).json();
  assert.equal(off.stories.length, 5);
  assert.equal(off.hasMore, false);
  assert.equal(off.nextCursor, null);
  assert.equal((await get(state, "/api/latest?before=garbage!!")).status, 400);
  assert.equal((await get(state, "/api/latest?offset=-1")).status, 400);
});

test("#৪২ search বাংলা রূপভেদ: য়/য, ং/ঙ, অঙ্ক — দুই দিকেই মেলে", async () => {
  assert.equal(foldSearchText("বাংলা"), foldSearchText("বাঙলা"));
  assert.equal(foldSearchText("হয়"), foldSearchText("হয"));
  assert.equal(foldSearchText("২০২৬"), foldSearchText("2026"));
  const state = emptyState();
  state.stories = [
    mk("s1", "prothomalo", "বাংলা ভাষার নতুন বই প্রকাশ ২০২৬ সালে"),
    mk("s2", "jagonews24", "বাঙলা নাটকের উৎসব শুরু হয় আজ"),
    mk("s3", "jugantor", "ক্রিকেটে জয় পেল দল"),
  ];
  const search = async (q) =>
    (await (await get(state, "/api/search?q=" + encodeURIComponent(q))).json())
      .stories.map((s) => s.id).sort();
  assert.deepEqual(await search("বাঙলা"), ["s1", "s2"]);
  assert.deepEqual(await search("বাংলা"), ["s1", "s2"]);
  assert.deepEqual(await search("হয"), ["s2"]);
  assert.deepEqual(await search("2026"), ["s1"]);
  assert.deepEqual(await search("বাংলা বই"), ["s1"]); // AND
});

// ---------- #৪২ health / #১৮ / #২২ ----------
test("#৪২+#২২ health সৎ অবস্থা: disabled/url-todo/never-run/error/empty/stale/ok", () => {
  const now = Date.now();
  const iso = (ms) => toDhakaISO(new Date(ms).toISOString());
  const src = (extra) => ({ id: "x", name: "X", type: "rss", url: "https://e.com/feed", enabled: true, ...extra });
  assert.equal(sourceHealthView(src({ enabled: false }), null, now).status, "disabled");
  assert.equal(sourceHealthView(src({ enabled: false, url: null }), null, now).status, "url-todo");
  assert.equal(sourceHealthView(src({}), null, now).status, "never-run");
  const err = sourceHealthView(src({}), {
    ok: false, itemCount: 5, error: "HTTP 403",
    lastAttemptAt: iso(now - 3600_000), lastSuccessAt: iso(now - 7200_000),
  }, now);
  assert.equal(err.status, "error");
  assert.equal(err.ok, false);
  const empty = sourceHealthView(src({}), {
    ok: false, itemCount: 0, error: "no-items",
    lastAttemptAt: iso(now), lastSuccessAt: iso(now),
  }, now);
  assert.equal(empty.status, "empty");
  assert.equal(empty.ok, false);
  const stale = sourceHealthView(src({}), {
    ok: true, itemCount: 10, error: null,
    lastAttemptAt: iso(now - 5 * 3600_000), lastSuccessAt: iso(now - 5 * 3600_000),
  }, now);
  assert.equal(stale.status, "stale");
  assert.equal(stale.ok, false);
  const ok = sourceHealthView(src({}), {
    ok: true, itemCount: 10, error: null,
    lastAttemptAt: iso(now), lastSuccessAt: iso(now),
  }, now);
  assert.deepEqual([ok.ok, ok.status], [true, "ok"]);
});

test("#১৮+#২২ home/config: sources-এ health+storyCount, categories count আসল", async () => {
  const state = emptyState();
  const nowIso = toDhakaISO(new Date().toISOString());
  state.stories = [
    mk("s1", "prothomalo", "জাতীয় খবর এক", nowIso),
    mk("s2", "prothomalo", "জাতীয় খবর দুই", nowIso),
    mk("s3", "jugantor", "খেলার খবর", nowIso, { category: "sports" }),
    mk("s4", "prothomalo", "সরানো খবর", nowIso, { takenDown: true }),
  ];
  state.health = {
    prothomalo: { ok: true, itemCount: 40, error: null, lastAttemptAt: nowIso, lastSuccessAt: nowIso },
    risingbd: { ok: false, itemCount: 0, error: "HTTP 403", lastAttemptAt: nowIso, lastSuccessAt: null },
    amdaniroptani: { ok: false, itemCount: 0, error: "no-items", lastAttemptAt: nowIso, lastSuccessAt: nowIso },
  };
  state.seedGeneratedAt = "2026-12-29T08:00:00+06:00";
  for (const path of ["/api/home", "/api/config"]) {
    const data = await (await get(state, path)).json();
    const byId = Object.fromEntries(data.sources.map((s) => [s.id, s]));
    assert.equal(byId.prothomalo.health.status, "ok", path);
    assert.equal(byId.prothomalo.storyCount, 2, path); // takedown বাদ
    assert.equal(byId.risingbd.health.status, "error", path);
    assert.equal(byId.risingbd.health.ok, false, path);
    assert.equal(byId.amdaniroptani.health.status, "empty", path);
    assert.equal(byId.samakal.health.status, "url-todo", path); // বন্ধ source-ও আছে
    assert.equal(byId.samakal.enabled, false, path);
    const cats = Object.fromEntries(data.categories.map((c) => [c.id, c.count]));
    assert.equal(cats.national, 2, path);
    assert.equal(cats.sports, 1, path);
    assert.equal(cats["trade-customs"], 0, path); // শূন্য বিভাগও countসহ
    assert.equal(data.seedGeneratedAt, "2026-12-29T08:00:00+06:00", path);
    assert.ok(data.dataAsOf, path);
  }
  const config = await (await get(state, "/api/config")).json();
  assert.ok(!("categoryMappings" in config), "admin mapping public config-এ নয়");
  const sources = await (await get(state, "/api/sources")).json();
  assert.ok(sources.sources.every((s) => s.health && s.health.status),
    "health কখনো null নয়");
});

test("#৪২ limited অর্থবহ: ৩ বাক্যে chip নয়, ২ বাক্যে chip", () => {
  const three = summarizeText({ title: "ফেরি বন্ধ", text:
    "ঘন কুয়াশায় ফেরি চলাচল বন্ধ রয়েছে। দুই পারে যানবাহনের সারি তৈরি হয়েছে। " +
    "যাত্রীদের ভোগান্তি বেড়েছে ঘাট এলাকায়।" });
  assert.equal(three.limited, false);
  const two = summarizeText({ title: "ফেরি বন্ধ", text:
    "ঘন কুয়াশায় ফেরি চলাচল বন্ধ রয়েছে। দুই পারে যানবাহনের সারি তৈরি হয়েছে।" });
  assert.equal(two.limited, true);
});

test("#৪২ USER_AGENT-এ ব্যক্তিগত email নেই, সংস্করণ 1.4", () => {
  assert.ok(!USER_AGENT.includes("@"), USER_AGENT);
  assert.match(USER_AGENT, /KhoborPataBot\/1\.4/);
});

test("#৪২ পুরোনো মোছা: datetime() তুলনা (string নয়), তারিখহীন বাইরেরও মোছে", async () => {
  const sqls = [];
  const fakeDb = {
    prepare(sql) {
      return { sql, bind() { return this; } };
    },
    async batch(stmts) { sqls.push(...stmts.map((s) => s.sql)); },
  };
  await saveIngestionToD1(fakeDb, [], [], null);
  const del = sqls.find((q) => q.includes("DELETE FROM stories"));
  assert.match(del, /datetime\(published_at\) < datetime\('now','-7 days'\)/);
  assert.match(del, /published_at IS NULL/);
  assert.ok(sqls.some((q) => q.includes("DELETE FROM push_queue")));
});

// ---------- নতুন audit ----------
test("নতুন: তারিখহীন খবর শেষে, ভবিষ্যতের তারিখ clamp, http ছবি https", () => {
  const dated = mk("d1", "x", "তারিখওয়ালা");
  const undated = mk("u1", "x", "তারিখহীন", null);
  assert.ok(compareStoriesDesc(dated, undated) < 0);
  assert.ok(compareStoriesDesc(undated, dated) > 0);
  const future = normalizeItem(
    { title: "ভবিষ্যৎ খবর", url: "https://e.com/f", categories: [],
      summaryRaw: "", bodyRaw: "", imageUrl: "http://e.com/i.jpg",
      publishedRaw: "2027-06-01T08:00:00+06:00" },
    { id: "x", name: "X", own: false }, {},
    { nowMs: Date.parse("2026-12-29T08:00:00+06:00") });
  assert.equal(future.publishedAt, "2026-12-29T08:00:00+06:00");
  assert.equal(future.imageUrl, "https://e.com/i.jpg");
});

test("নতুন: HEAD চলে, অজানা source 404, mapping substring ভুল নয়", async () => {
  const state = emptyState();
  state.stories = [mk("s1", "prothomalo", "খবর")];
  const head = await handleRequest(new Request("http://x/api/home", { method: "HEAD" }),
    state, {}, memoryStore(state));
  assert.equal(head.status, 200);
  assert.equal(await head.text(), "");
  assert.equal((await get(state, "/api/latest?source=nope")).status, 404);
  assert.notEqual(
    mapCategory(["esports"], "https://e.com/x", "গেমের খবর", { sports: "sports" }),
    "sports");
  assert.equal(
    mapCategory(["Sports"], "https://e.com/x", "খবর", { sports: "sports" }),
    "sports");
});

test("নতুন: ingestion ০-item ok=false, তারিখহীন বাইরের খবর বাদ", async () => {
  const emptyFeed = async () => new Response(
    `<?xml version="1.0"?><rss><channel></channel></rss>`, { status: 200 });
  const r1 = await ingestSource(
    { id: "x", name: "X", type: "rss", own: false, enabled: true, url: "https://e.com/feed" },
    { fetchImpl: emptyFeed });
  assert.equal(r1.health.ok, false);
  assert.equal(r1.health.error, "no-items");
  assert.ok(r1.health.lastSuccessAt);

  const undatedFeed = async () => new Response(
    `<?xml version="1.0"?><rss><channel>` +
    `<item><title>তারিখহীন খবর</title><link>https://e.com/1</link></item>` +
    `<item><title>তারিখওয়ালা খবর</title><link>https://e.com/2</link>` +
    `<pubDate>Tue, 29 Dec 2026 02:00:00 +0000</pubDate></item>` +
    `</channel></rss>`, { status: 200 });
  const r2 = await ingestSource(
    { id: "x", name: "X", type: "rss", own: false, enabled: true, url: "https://e.com/feed" },
    { fetchImpl: undatedFeed });
  assert.deepEqual(r2.stories.map((s) => s.title), ["তারিখওয়ালা খবর"]);
});

test("নতুন: anchor takedown হলে cluster শিরোনাম দৃশ্যমান সদস্যের", async () => {
  const state = emptyState();
  const a = mk("a1", "prothomalo", "কুয়াশায় ফেরি বন্ধ দৌলতদিয়ায়",
    "2026-12-29T07:00:00+06:00", { takenDown: true });
  const b = mk("b1", "jagonews24", "ঘন কুয়াশায় দৌলতদিয়া-পাটুরিয়ায় ফেরি বন্ধ",
    "2026-12-29T07:30:00+06:00");
  const d = mk("d1", "jugantor", "দৌলতদিয়ায় কুয়াশার কারণে ফেরি চলাচল বন্ধ",
    "2026-12-29T08:00:00+06:00");
  state.stories = [a, b, d];
  state.clusters = buildClusters([a, b, d]);
  const home = await (await get(state, "/api/home")).json();
  assert.equal(home.clusters.length, 1);
  assert.equal(home.clusters[0].title, b.title);
  assert.deepEqual(home.clusters[0].storyIds, ["b1", "d1"]);
  assert.equal(home.clusters[0].sourceCount, 2);
});

test("নতুন: schema/worker-এ পুরোনো লেখা নেই, KV binding অব্যবহৃত বলে বাদ", () => {
  const read = (p) => readFileSync(new URL(p, import.meta.url), "utf8");
  assert.ok(!read("../schema.sql").includes("0.1.0-mvp"));
  assert.ok(!read("../src/worker.js").includes("deploy করা হয়নি"));
  assert.ok(!read("../wrangler.toml").includes("[[kv_namespaces]]"));
  const pkg = JSON.parse(read("../package.json"));
  assert.equal(pkg.version, "1.4.0");
});

test("নতুন: য় precomposed রূপেও stem/জেলা-রক্ষা কাজ করে (NFC)", () => {
  // কিছু feed-এ য় আসে U+09DF রূপে, stemmer-এর প্রত্যয় য+় রূপের —
  // NFC ছাড়া চুয়াডাঙ্গায়/কুমিল্লায় জেলা হিসেবে ধরা পড়ত না
  const a = mk("a1", "jugantor",
    "চু\u09dfাডাঙ্গা\u09df কার্যক্রম নিষিদ্ধ আ.লীগ কার্যাল\u09dfে আগুন",
    "2026-12-29T07:00:00+06:00");
  const b = mk("b1", "jagonews24",
    "চু\u09dfাডাঙ্গা\u09df আওয়ামী লীগ কার্যাল\u09dfে আগুন",
    "2026-12-29T07:30:00+06:00");
  const c = mk("c1", "dhakapost",
    "কুমিল্লা\u09df কার্যক্রম নিষিদ্ধ আ.লীগের অফিসে আগুন",
    "2026-12-29T08:00:00+06:00");
  const clusters = buildClusters([a, b, c]);
  assert.equal(clusters.length, 1);
  assert.deepEqual([...clusters[0].storyIds].sort(), ["a1", "b1"],
    "আলাদা জেলার একই ছাঁচের ঘটনা এক cluster নয়");
});
