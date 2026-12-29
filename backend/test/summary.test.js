import { test } from "node:test";
import assert from "node:assert/strict";
import {
  splitSentences, summarizeCluster, summarizeStory, summarizeText,
  summarizeWithAI, summarizeStorySmart,
} from "../src/summary.js";
import { normalizeItem, buildClusters } from "../src/normalize.js";
import { handleRequest } from "../src/app.js";
import { emptyState, memoryStore } from "../src/store.js";

const LONG = [
  "ঘন কুয়াশার কারণে দৌলতদিয়া-পাটুরিয়া নৌরুটে ফেরি চলাচল বন্ধ রয়েছে।",
  "মঙ্গলবার ভোর ৫টা থেকে ফেরি চলাচল বন্ধ রাখা হয়েছে বলে জানিয়েছে বিআইডব্লিউটিসি।",
  "নৌরুটের দুই পারে অন্তত ৩৫০ যানবাহন আটকা পড়েছে।",
  "কুয়াশা কেটে গেলে ফেরি চলাচল আবার শুরু হবে বলে জানানো হয়েছে।",
  "যাত্রীদের দুর্ভোগ কমাতে ঘাটে অতিরিক্ত কর্মী মোতায়েন করা হয়েছে।",
  "আবহাওয়া অধিদপ্তর জানিয়েছে, আগামী দুই দিন কুয়াশা থাকতে পারে।",
  "গত সপ্তাহেও একই নৌরুটে দুইবার ফেরি বন্ধ ছিল।",
  "ট্রাকচালকদের ঘাট এলাকায় সারিবদ্ধভাবে অপেক্ষা করতে দেখা গেছে।",
].join(" ");

test("বাক্য ভাগ: দাঁড়ি/প্রশ্ন, দশমিক ও সংক্ষেপ ভাঙে না", () => {
  const s = splitSentences("দাম বেড়েছে ২.৫ শতাংশ। ড. রহিম বললেন, পরিস্থিতি স্বাভাবিক? হ্যাঁ, এখন ঠিক আছে।");
  assert.equal(s.length, 3);
  assert.match(s[0], /২\.৫/);
  assert.match(s[1], /ড\. রহিম/);
});

test("extractive সামারি: ২-৩ বাক্য text + ৩-৫ bullet, limited=false", () => {
  const r = summarizeText({ title: "কুয়াশায় ফেরি বন্ধ", text: LONG });
  assert.equal(r.method, "extractive");
  assert.equal(r.limited, false);
  assert.ok(r.bullets.length >= 3 && r.bullets.length <= 5);
  assert.ok(splitSentences(r.text).length >= 2);
  // bullet ও text-এর বাক্য আলাদা
  for (const b of r.bullets) assert.ok(!r.text.includes(b));
});

test("headline পুনরাবৃত্তি ও duplicate বাক্য বাদ", () => {
  const title = "ঘন কুয়াশায় দৌলতদিয়া-পাটুরিয়ায় ফেরি বন্ধ";
  const text = `${title}। ${LONG} নৌরুটের দুই পারে অন্তত ৩৫০ যানবাহন আটকা পড়েছে।`;
  const r = summarizeText({ title, text });
  assert.ok(!r.text.startsWith(title));
  const all = r.text + " " + r.bullets.join(" ");
  assert.equal(all.split("৩৫০ যানবাহন").length - 1, 1); // duplicate একবারই
});

test("সংখ্যা/তারিখ হুবহু থাকে, বানানো সংখ্যা আসে না", () => {
  const r = summarizeText({ title: "ফেরি বন্ধ", text: LONG });
  const outNumbers = (r.text + r.bullets.join(" ")).match(/[০-৯0-9]+/g) || [];
  const srcNumbers = new Set(LONG.match(/[০-৯0-9]+/g));
  for (const n of outNumbers) assert.ok(srcNumbers.has(n), `বানানো সংখ্যা: ${n}`);
  assert.ok((r.text + r.bullets.join(" ")).includes("৩৫০") ||
            (r.text + r.bullets.join(" ")).includes("৫টা"));
});

test("তথ্য কম হলে limited=true ও সামারি ছোট; খালি হলে খালি কিন্তু field থাকে", () => {
  const short = summarizeText({ title: "খেলা", text: "আজ সন্ধ্যায় ম্যাচ শুরু হবে।" });
  assert.equal(short.limited, true);
  assert.equal(short.text, "আজ সন্ধ্যায় ম্যাচ শুরু হবে।");
  assert.deepEqual(short.bullets, []);

  const empty = summarizeText({ title: "শুধু headline", text: "" });
  assert.deepEqual(empty, { text: "", bullets: [], limited: true, method: "extractive" });

  // কাটা বাক্য ক্রিয়াপদে শেষ হওয়া সম্পূর্ণ বাক্য হলে "…" ঝেড়ে
  // সম্পূর্ণ বাক্য হিসেবেই থাকে (অর্ধেক বাক্য নয়), limited লেবেলসহ
  const truncated = summarizeText({ title: "খবর", text: "আগুন লেগেছে কার্যালয়ে, কারা দিয়েছে জানা যায়নি..." });
  assert.equal(truncated.text, "আগুন লেগেছে কার্যালয়ে, কারা দিয়েছে জানা যায়নি।");
  assert.equal(truncated.limited, true);
  assert.deepEqual(truncated.bullets, []);
  // সম্পূর্ণ বাক্য থাকলে কাটা বাক্য বাদ
  const mixed = summarizeText({ title: "খবর",
    text: "কার্যালয়ে আগুন লেগেছে সকালে। কারা দিয়েছে জানা যায়নি এখনো..." });
  assert.ok(!mixed.text.includes("..."));
});

test("caption/credit/আরও-পড়ুন বাক্য বাদ", () => {
  const text = `ছবি: সংগৃহীত, Wikimedia Commons। ${LONG} আরও পড়ুন: আগের খবরটি এখানে।`;
  const r = summarizeText({ title: "ফেরি বন্ধ", text });
  const all = r.text + r.bullets.join(" ");
  assert.ok(!all.includes("Wikimedia"));
  assert.ok(!all.includes("আরও পড়ুন"));
  const wp = summarizeText({ title: "ফেরি বন্ধ",
    text: LONG + " ] The post ফেরি বন্ধ appeared first on অর্থসূচক ." });
  assert.ok(!(wp.text + wp.bullets.join(" ")).includes("appeared first on"));
});

test("cluster যৌথ সামারি: মিলের পয়েন্ট আসে, duplicate থাকে না", () => {
  const mk = (id, sourceId, title, summary) => ({
    id, sourceId, sourceName: sourceId, title, summary, imageUrl: null,
    url: `https://e.com/${id}`, publishedAt: "2026-12-29T08:00:00+06:00",
    category: "national", district: null, own: false, bodyText: null,
  });
  const stories = [
    mk("s1", "a", "কুয়াশায় দৌলতদিয়া পাটুরিয়া ফেরি বন্ধ",
      "ঘন কুয়াশায় দৌলতদিয়া-পাটুরিয়া নৌরুটে ফেরি বন্ধ রয়েছে। দুই পারে ৩৫০ যানবাহন আটকা পড়েছে। ভোর ৫টা থেকে চলাচল বন্ধ।"),
    mk("s2", "b", "ঘন কুয়াশায় দৌলতদিয়া-পাটুরিয়ায় ফেরি চলাচল বন্ধ",
      "ঘন কুয়াশার কারণে দৌলতদিয়া-পাটুরিয়া নৌরুটে ফেরি চলাচল বন্ধ। যানবাহন আটকা পড়েছে দুই পারেই। কুয়াশা কাটলে চলাচল শুরু হবে।"),
    mk("s3", "c", "দৌলতদিয়া পাটুরিয়া নৌরুটে কুয়াশায় ফেরি বন্ধ",
      "দৌলতদিয়া-পাটুরিয়া নৌরুটে ফেরি বন্ধ থাকায় যাত্রীরা দুর্ভোগে পড়েছেন। বিআইডব্লিউটিসি জানিয়েছে কুয়াশা কাটলেই ফেরি ছাড়বে।"),
  ];
  for (const s of stories) s.autoSummary = summarizeStory(s);
  const clusters = buildClusters(stories);
  assert.equal(clusters.length, 1);
  const r = clusters[0].autoSummary;
  assert.ok(r.text.includes("ফেরি"));
  assert.ok(r.text.includes("দৌলতদিয়া"));
  const sentences = splitSentences(r.text + " " + r.bullets.join(" "));
  assert.equal(new Set(sentences).size, sentences.length); // duplicate বাক্য নেই
  // সরাসরি summarizeCluster-ও একই আকার দেয়
  const direct = summarizeCluster(clusters[0], new Map(stories.map((s) => [s.id, s])));
  assert.equal(direct.method, "extractive");
});

test("normalize: বাইরের খবরে description থেকে, পুরো feed-body থেকে নয়; নিজের খবরে body থেকে", () => {
  const item = {
    title: "পরীক্ষা খবর", url: "https://e.com/1", imageUrl: null,
    summaryRaw: LONG, bodyRaw: "গোপন পুরো লেখার বাক্য যা সামারিতে আসবে না। ".repeat(30),
    publishedRaw: "2026-12-29T08:00:00+06:00", categories: [],
  };
  const ext = normalizeItem(item, { id: "x", name: "X", own: false });
  assert.equal(ext.bodyText, null);
  assert.ok(ext.autoSummary.text.length > 0);
  assert.ok(!(ext.autoSummary.text + ext.autoSummary.bullets.join(" ")).includes("গোপন পুরো লেখা"));
  assert.ok(ext.summaryHash);

  const own = normalizeItem(
    { ...item, summaryRaw: "", bodyRaw: LONG },
    { id: "y", name: "Y", own: true });
  assert.ok(own.bodyText.includes("ফেরি"));
  assert.equal(own.autoSummary.limited, false);
  assert.ok(own.autoSummary.bullets.length >= 3);
});

test("Workers AI: binding/toggle না থাকলে extractive; ব্যর্থ/বানানো সংখ্যায় fallback", async () => {
  const story = { title: "ফেরি বন্ধ", summary: LONG, own: false, bodyText: null };
  // toggle off
  let r = await summarizeStorySmart({ AI: { run: async () => { throw new Error("ডাকা উচিত নয়"); } } }, false, story);
  assert.equal(r.aiUsed, false);
  assert.equal(r.summary.method, "extractive");
  // toggle on কিন্তু binding নেই (local অবস্থা)
  r = await summarizeStorySmart({}, true, story);
  assert.equal(r.aiUsed, false);
  // AI ব্যর্থ (quota ইত্যাদি)
  r = await summarizeStorySmart({ AI: { run: async () => { throw new Error("quota"); } } }, true, story);
  assert.equal(r.aiUsed, false);
  assert.equal(r.summary.method, "extractive");
  // AI বানানো সংখ্যা দিলে বাতিল
  const badAi = { AI: { run: async () => ({ response: JSON.stringify({
    text: "মোট ৯৯৯৯ যানবাহন আটকা পড়েছে নৌরুটে।", bullets: ["এক", "দুই", "তিন"] }) }) } };
  assert.equal(await summarizeWithAI(badAi, { title: story.title, text: LONG }), null);
  // AI ঠিক JSON + মূল সংখ্যা দিলে গৃহীত (mock — আসল AI local-এ পরীক্ষা হয়নি)
  const goodAi = { AI: { run: async () => ({ response: JSON.stringify({
    text: "কুয়াশায় ফেরি বন্ধ, ৩৫০ যানবাহন আটকা।",
    bullets: ["ভোর ৫টা থেকে বন্ধ", "দুই পারে যানবাহন আটকা", "কুয়াশা কাটলে শুরু হবে"] }) }) } };
  r = await summarizeStorySmart(goodAi, true, story);
  assert.equal(r.aiUsed, true);
  assert.equal(r.summary.method, "workers-ai");
});

test("API: সব route-এ autoSummary; admin toggle default off ও regenerate token-সুরক্ষিত", async () => {
  const state = emptyState();
  const mk = (id, sourceId, title) => ({
    id, sourceId, sourceName: sourceId, title, summary: LONG, imageUrl: null,
    url: `https://e.com/${id}`, publishedAt: "2026-12-29T08:00:00+06:00",
    category: "national", district: null, own: false, bodyText: null, rawCategory: "",
  });
  state.stories = [
    mk("s1", "risingbd", "ঘন কুয়াশায় দৌলতদিয়া পাটুরিয়ায় ফেরি বন্ধ"),
    mk("s2", "jagonews24", "ঘন কুয়াশায় দৌলতদিয়া-পাটুরিয়া নৌরুটে ফেরি চলাচল বন্ধ"),
  ];
  state.clusters = buildClusters(state.stories);
  const env = { ADMIN_TOKEN: "test-token" };
  const get = async (p) => (await handleRequest(new Request("http://x" + p), state, env, memoryStore(state))).json();
  const post = (p, body, token = "test-token") => handleRequest(new Request("http://x" + p, {
    method: "POST",
    headers: { authorization: `Bearer ${token}`, "content-type": "application/json" },
    body: JSON.stringify(body),
  }), state, env, memoryStore(state));

  const shape = (a) => a && typeof a.text === "string" && Array.isArray(a.bullets) &&
    typeof a.limited === "boolean" && typeof a.method === "string";

  const config = await get("/api/config");
  assert.equal(config.aiSummary, false); // default off

  const home = await get("/api/home");
  assert.ok(home.stories.length >= 1 && home.stories.every((s) => shape(s.autoSummary)));
  assert.ok(home.clusters.length >= 1 && shape(home.clusters[0].autoSummary));

  const latest = await get("/api/latest");
  assert.ok(latest.stories.every((s) => shape(s.autoSummary)));
  const cat = await get("/api/categories/national");
  assert.ok(cat.stories.every((s) => shape(s.autoSummary)));
  const search = await get("/api/search?q=" + encodeURIComponent("ফেরি"));
  assert.ok(search.stories.every((s) => shape(s.autoSummary)));

  const detail = await get("/api/story/s1");
  assert.ok(shape(detail.story.autoSummary));
  assert.ok(detail.sameEvent.every((s) => shape(s.autoSummary)));

  const cmp = await get("/api/cluster/" + state.clusters[0].id);
  assert.ok(shape(cmp.comparison.autoSummary));
  assert.ok(cmp.comparison.timeline.every((t) => shape(t.autoSummary)));

  // admin: token ছাড়া 401
  assert.equal((await post("/api/admin/summary/regenerate", { storyId: "s1" }, "wrong")).status, 401);
  assert.equal((await post("/api/admin/ai-summary", { enabled: true }, "wrong")).status, 401);

  // regenerate (AI binding নেই -> extractive, সৎভাবে method জানায়)
  const regen = await (await post("/api/admin/summary/regenerate", { storyId: "s1" })).json();
  assert.equal(regen.ok, true);
  assert.equal(regen.method, "extractive");
  assert.ok(shape(regen.autoSummary));

  const regenCluster = await (await post("/api/admin/summary/regenerate",
    { clusterId: state.clusters[0].id })).json();
  assert.ok(shape(regenCluster.autoSummary));

  // toggle on: binding না থাকায় aiBindingPresent=false জানানো হয়
  const toggle = await (await post("/api/admin/ai-summary", { enabled: true })).json();
  assert.equal(toggle.aiSummary, true);
  assert.equal(toggle.aiBindingPresent, false);
  const regenAll = await (await post("/api/admin/summary/regenerate", { all: true })).json();
  assert.equal(regenAll.stories, 2);
  assert.equal(regenAll.methods["workers-ai"], 0);
  assert.equal(regenAll.methods.extractive, 2);
});

test("সামারি: description-এর সব তথ্য ব্যবহার — ৫ বাক্যে ২+৩, ৪ বাক্যে ২+২, কাটা শেষ বাক্য উদ্ধার", () => {
  const five = [
    "ঘন কুয়াশার কারণে দৌলতদিয়া-পাটুরিয়া নৌরুটে ফেরি চলাচল বন্ধ রয়েছে।",
    "মঙ্গলবার ভোর ৫টা থেকে ফেরি চলাচল বন্ধ রাখা হয়েছে বলে জানিয়েছে বিআইডব্লিউটিসি।",
    "নৌরুটের দুই পারে অন্তত ৩৫০ যানবাহন আটকা পড়েছে।",
    "যাত্রীদের দুর্ভোগ কমাতে ঘাটে অতিরিক্ত কর্মী মোতায়েন করা হয়েছে।",
    "আবহাওয়া অধিদপ্তর জানিয়েছে, আগামী দুই দিন কুয়াশা থাকতে পারে।",
  ].join(" ");
  const r5 = summarizeText({ title: "কুয়াশায় ফেরি বন্ধ", text: five });
  assert.equal(splitSentences(r5.text).length, 2);
  assert.equal(r5.bullets.length, 3);
  assert.equal(r5.limited, false);
  // ৫ বাক্যের সবকটাই সামারিতে (text+bullet) — কোনো তথ্য ফেলা নয়
  for (const s of splitSentences(five))
    assert.ok(r5.text.includes(s) || r5.bullets.includes(s), `বাদ পড়েছে: ${s}`);

  const r4 = summarizeText({ title: "কুয়াশায় ফেরি বন্ধ",
    text: five.split("। ").slice(0, 4).join("। ") + "।" });
  assert.equal(splitSentences(r4.text).length, 2);
  assert.equal(r4.bullets.length, 2);
  // audit #৪২: ৪ বাক্যের পূর্ণাঙ্গ সামারিতে limited chip নয় (আগে ৫-এর
  // কম হলেই chip আসত বলে প্রায় সব কার্ডেই থাকত); সব বাক্য ব্যবহৃত
  assert.equal(r4.limited, false);

  // description-এর শেষ বাক্য "…" দিয়ে কাটা কিন্তু সম্পূর্ণ বাক্য —
  // আগের নিয়মে বাদ পড়ে সামারি এক বাক্যে নেমে আসত
  const rTrunc = summarizeText({ title: "কুয়াশায় ফেরি বন্ধ",
    text: "ঘন কুয়াশার কারণে দৌলতদিয়া-পাটুরিয়া নৌরুটে ফেরি চলাচল বন্ধ রয়েছে। " +
      "নৌরুটের দুই পারে অন্তত ৩৫০ যানবাহন আটকা পড়েছে এবং যাত্রীদের দুর্ভোগ বেড়েছে..." });
  assert.equal(splitSentences(rTrunc.text).length, 2);
  assert.ok(rTrunc.text.includes("৩৫০ যানবাহন"));
  assert.ok(!rTrunc.text.includes("..."));
  assert.equal(rTrunc.limited, true);
});

test("normalize: সংরক্ষিত summary বাক্যের সীমানায় কাটে, অর্ধেক বাক্য থাকে না", () => {
  const item = {
    title: "কুয়াশায় দৌলতদিয়া-পাটুরিয়ায় ফেরি বন্ধ", url: "https://e.com/9",
    imageUrl: null, summaryRaw: LONG, bodyRaw: "",
    publishedRaw: "2026-12-29T08:00:00+06:00", categories: [],
  };
  const ext = normalizeItem(item, { id: "x", name: "X", own: false });
  assert.ok(ext.summary.length <= 280);
  assert.ok(ext.summary.endsWith("।"), `summary অর্ধেক বাক্যে কাটা: ${ext.summary}`);
  assert.ok(!ext.summary.includes("…"));
  // ingestion সামারি: ২-৩ বাক্য + ৩-৫ bullet, সংখ্যা হুবহু
  assert.ok(splitSentences(ext.autoSummary.text).length >= 2);
  assert.ok(ext.autoSummary.bullets.length >= 3);
  assert.ok((ext.autoSummary.text + ext.autoSummary.bullets.join(" ")).includes("৩৫০"));
});

test("cluster সামারি: sitemap পত্রিকা (summary নেই) থাকলেও ২ পত্রিকার তথ্যে পূর্ণ সামারি", () => {
  const mk = (id, sourceId, title, summary) => ({
    id, sourceId, sourceName: sourceId, title, summary, imageUrl: null,
    url: `https://e.com/${id}`, publishedAt: "2026-12-29T08:00:00+06:00",
    category: "national", district: null, own: false, bodyText: null,
  });
  const stories = [
    mk("s1", "risingbd", "ঘন কুয়াশায় দৌলতদিয়া পাটুরিয়ায় ফেরি বন্ধ", LONG),
    mk("s2", "jagonews24", "কুয়াশায় দৌলতদিয়া-পাটুরিয়া নৌরুটে ফেরি চলাচল বন্ধ",
      "কুয়াশার কারণে ফেরি বন্ধ থাকায় ঘাটে যানবাহনের দীর্ঘ সারি তৈরি হয়েছে। " +
      "বিআইডব্লিউটিসির কর্মকর্তারা জানিয়েছেন, দৃষ্টিসীমা বাড়লেই ফেরি ছাড়বে। " +
      "আটকা পড়া যাত্রীদের জন্য ঘাটে পানি ও খাবারের ব্যবস্থা করা হয়েছে।"),
    mk("s3", "jugantor", "দৌলতদিয়ায় কুয়াশার কারণে ফেরি চলাচল বন্ধ", ""), // sitemap
    mk("s4", "tbsbangla", "পাটুরিয়া ঘাটে কুয়াশায় ফেরি বন্ধ রয়েছে", ""), // sitemap
  ];
  for (const s of stories) s.autoSummary = summarizeStory(s);
  const clusters = buildClusters(stories);
  assert.equal(clusters.length, 1);
  assert.equal(clusters[0].sourceCount, 4);
  const r = clusters[0].autoSummary;
  assert.ok(splitSentences(r.text).length >= 2);
  assert.ok(r.bullets.length >= 3);
  assert.equal(r.limited, false);
});

test("home payload: slim সামারি অর্ধেক বাক্যে কাটে না", async () => {
  const state = emptyState();
  state.stories = [{
    id: "s1", sourceId: "risingbd", sourceName: "রাইজিংবিডি",
    title: "কুয়াশায় ফেরি বন্ধ", summary: LONG, imageUrl: null,
    url: "https://e.com/s1", publishedAt: "2026-12-29T08:00:00+06:00",
    category: "national", district: null, own: false, bodyText: null,
    rawCategory: "", autoSummary: summarizeText({ title: "কুয়াশায় ফেরি বন্ধ", text: LONG }),
  }];
  const home = await (await handleRequest(
    new Request("http://x/api/home"), state, {}, memoryStore(state))).json();
  const a = home.stories[0].autoSummary;
  assert.ok(a.text.endsWith("।") && !a.text.includes("…"), `home text অর্ধেক বাক্য: ${a.text}`);
  for (const b of a.bullets)
    assert.ok(b.endsWith("।") && !b.includes("…"), `home bullet অর্ধেক বাক্য: ${b}`);
  assert.ok(!home.stories[0].summary.includes("…") ||
    home.stories[0].summary.endsWith("।"));
});
