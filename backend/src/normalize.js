// Normalize: সময় (Asia/Dhaka ISO), বিভাগ mapping (১৫), জেলা চেনা (৬৪),
// duplicate বাদ, একই ঘটনার cluster।
import { CATEGORY_IDS, DISTRICTS, LIMITS } from "./config.js";
import { stripHtml } from "./parse.js";
import { ensureStorySummary, storySummaryHash, summarizeCluster, summarizeStory } from "./summary.js";

/** যেকোনো feed তারিখ -> "2026-12-29T08:24:51+06:00" (Asia/Dhaka; বাংলাদেশে DST নেই) */
export function toDhakaISO(raw) {
  if (!raw) return null;
  let s = String(raw).trim();
  // timezone ছাড়া তারিখ এলে ঢাকার সময় ধরা হয় (স্থানীয় পত্রিকার feed)
  if (/^\d{4}-\d{2}-\d{2}[T ]\d{2}:\d{2}(:\d{2})?$/.test(s)) s = s.replace(" ", "T") + "+06:00";
  const t = Date.parse(s);
  if (!Number.isFinite(t)) return null;
  const d = new Date(t + 6 * 3600_000);
  return d.toISOString().replace(/\.\d{3}Z$/, "+06:00");
}

export function truncate(text, max) {
  const t = String(text || "").replace(/\s+/g, " ").trim();
  if (t.length <= max) return t;
  const cut = t.slice(0, max);
  const lastSpace = cut.lastIndexOf(" ");
  return (lastSpace > max * 0.6 ? cut.slice(0, lastSpace) : cut).trim() + "…";
}

export function canonicalUrl(url) {
  try {
    const u = new URL(url);
    for (const k of [...u.searchParams.keys()])
      if (/^(utm_|fbclid|gclid|ref$|output$)/i.test(k)) u.searchParams.delete(k);
    u.hash = "";
    return u.toString().replace(/\/$/, "");
  } catch {
    return String(url || "").trim();
  }
}

function hashId(str) {
  let h1 = 0x811c9dc5, h2 = 0x01000193;
  for (let i = 0; i < str.length; i++) {
    h1 = Math.imul(h1 ^ str.charCodeAt(i), 0x01000193) >>> 0;
    h2 = Math.imul(h2 + str.charCodeAt(i), 0x85ebca6b) >>> 0;
  }
  return h1.toString(16).padStart(8, "0") + h2.toString(16).padStart(8, "0");
}

export const storyId = (url) => "s_" + hashId(canonicalUrl(url));

// কাঁচা বিভাগ/URL path/শিরোনাম -> ১৫ বিভাগের একটি। ক্রম গুরুত্বপূর্ণ (আগেরটা আগে মিলবে)।
const CATEGORY_RULES = [
  ["trade-customs", /আমদানি|রপ্তানি|কাস্টমস|customs|import|export|বন্দর|শুল্ক/i],
  ["sports", /খেলা|ক্রিকেট|ফুটবল|sports|cricket|football|বিপিএল|টাইগার/i],
  ["entertainment", /বিনোদন|entertainment|showbiz|সিনেমা|নাটক|গান|অভিনেতা|অভিনেত্রী/i],
  ["technology", /প্রযুক্তি|technology|tech|মোবাইল|ইন্টারনেট|সফটওয়্যার|\bAI\b/i],
  ["education", /শিক্ষা|education|বিশ্ববিদ্যালয়|স্কুল|কলেজ|পরীক্ষা|ভর্তি/i],
  ["jobs", /চাকরি|jobs?|নিয়োগ|career/i],
  ["health", /স্বাস্থ্য|health|হাসপাতাল|চিকিৎসা|ডেঙ্গু|রোগ/i],
  ["religion", /ধর্ম|religion|ইসলাম|মসজিদ|হজ|ওয়াজ/i],
  ["history-feature", /ইতিহাস|history|ফিচার|feature|মুক্তিযুদ্ধের গল্প/i],
  ["video", /ভিডিও|video/i],
  ["economy", /অর্থনীতি|ব্যবসা|economy|business|বাণিজ্য|শেয়ারবাজার|ব্যাংক|মূল্যস্ফীতি|টাকা/i],
  ["international", /আন্তর্জাতিক|international|world|বিশ্ব|যুক্তরাষ্ট্র|ভারত|চীন|গাজা|ইউক্রেন/i],
  ["politics", /রাজনীতি|politics|নির্বাচন|দল|সরকার|মন্ত্রী|সংসদ|বিএনপি|আওয়ামী/i],
  ["district", /জেলা|সারাদেশ|district|দেশজুড়ে|country|গ্রাম/i],
  ["national", /জাতীয়|national|বাংলাদেশ|ঢাকা/i],
];

export function mapCategory(rawCategories, url, title, overrides = {}) {
  const rawJoined = (rawCategories || []).join(" | ");
  for (const [raw, cat] of Object.entries(overrides || {}))
    if (raw && rawJoined.includes(raw) && CATEGORY_IDS.has(cat)) return cat;
  let path = "";
  try { path = decodeURIComponent(new URL(url).pathname); } catch { /* ignore */ }
  const haystacks = [rawJoined, path, title || ""];
  for (const hay of haystacks)
    for (const [cat, re] of CATEGORY_RULES) if (re.test(hay)) return cat;
  return "national";
}

const DISTRICTS_BY_LENGTH = [...DISTRICTS].sort((a, b) => b.length - a.length);
export function detectDistrict(title, summary = "") {
  const hay = `${title || ""} ${summary || ""}`;
  for (const d of DISTRICTS_BY_LENGTH) if (hay.includes(d)) return d;
  return null;
}

/** parse করা item + source -> story record (seed/API আকার + অভ্যন্তরীণ rawCategory) */
export function normalizeItem(item, source, overrides = {}) {
  const publishedAt = toDhakaISO(item.publishedRaw);
  const summaryText = stripHtml(item.summaryRaw || "");
  const own = !!source.own;
  // Copyright নিয়ম: বাইরের খবরে পুরো লেখা কখনো নয় — feed-এ এলেও summary ছোট করে কাটা।
  // summary না থাকলে পুরো লেখা থেকে শুধু প্রথম ~২৮০ অক্ষর কেটে summary (পুরো লেখা সংরক্ষণ নয়)
  const summary = truncate(summaryText || stripHtml(item.bodyRaw || ""), LIMITS.summaryChars);
  const bodyText = own
    ? truncate(stripHtml(item.bodyRaw || "").replace(/\n{3,}/g, "\n\n"), LIMITS.ownBodyChars) || null
    : null;
  const story = {
    id: storyId(item.url),
    sourceId: source.id,
    sourceName: source.name,
    title: item.title.replace(/\s+/g, " ").trim(),
    summary,
    imageUrl: item.imageUrl || null,
    url: canonicalUrl(item.url),
    publishedAt,
    category: mapCategory(item.categories, item.url, item.title, overrides),
    district: detectDistrict(item.title, summary),
    own,
    bodyText,
    rawCategory: (item.categories || []).join(" | "),
  };
  // Auto summary ইনপুট: নিজের হলে পুরো bodyText; বাইরের হলে feed-এর
  // description যতটা এসেছে ততটা (description না থাকলে আগের ≤২৮০ অক্ষরের
  // summary-ই) — feed-এর পুরো লেখা (content:encoded) থেকে সামারি নয়।
  const summaryInput = own ? bodyText : (summaryText || summary);
  story.autoSummary = summarizeStory(story, summaryInput);
  // hash সংরক্ষিত field (title+summary/bodyText) থেকে — cache মিল যাচাই স্থির থাকে
  story.summaryHash = storySummaryHash(story);
  return story;
}

// \p{M} জরুরি: বাংলা কার/মাত্রা (া ি ু ় ং) combining mark — বাদ গেলে শব্দ ভেঙে যায়
const normHeadline = (t) => String(t || "").toLowerCase().replace(/[^\p{L}\p{M}\p{N}]+/gu, " ").trim();

/** Duplicate বাদ: একই URL, অথবা একই source-এ একই headline।
 *  ভিন্ন পত্রিকায় একই headline duplicate নয় — সেটা cluster-এর উপাদান, থাকে। */
export function dedupe(stories) {
  const seenUrl = new Set(), seenHeadline = new Set(), out = [];
  const sorted = [...stories].sort((a, b) => String(b.publishedAt).localeCompare(String(a.publishedAt)));
  for (const s of sorted) {
    const u = canonicalUrl(s.url), h = s.sourceId + "|" + normHeadline(s.title);
    if (seenUrl.has(u) || (h && seenHeadline.has(h))) continue;
    seenUrl.add(u); if (h) seenHeadline.add(h);
    out.push(s);
  }
  return out;
}

// --- Cluster: headline শব্দ-মিল + সময়ের জানালা ---
const STOPWORDS = new Set([
  "করে", "করেন", "হলো", "হয়েছে", "হবে", "আছে", "ছিল", "থেকে", "জন্য", "নিয়ে", "বলে",
  "এবং", "আর", "ও", "না", "কি", "কী", "এই", "সেই", "এক", "দুই", "আজ", "কাল", "পর",
  "মধ্যে", "সঙ্গে", "দিয়ে", "হয়ে", "যে", "তা", "তিনি", "তারা", "খবর", "বাংলাদেশ",
]);

// তারিখ ঘটনার পরিচয় নয়: "আজকের নামাজের সময়সূচি: ২৯ ডিসেম্বর ২০২৬" আর
// "আজকের খেলা: ২৯ ডিসেম্বর ২০২৬" শুধু তারিখের তিন শব্দে মিলে এক cluster
// হয়ে যেত। তাই headline থেকে তারিখের অংশ (দিন-মাস-বছর) token-এর আগেই বাদ।
// সংখ্যা সাধারণভাবে বাদ নয় — "নিহত ৭", "৩০০ নম্বরের" ঘটনার তথ্য, থাকে।
const MONTHS = new Set([
  "জানুয়ারি", "ফেব্রুয়ারি", "মার্চ", "এপ্রিল", "মে", "জুন", "জুলাই", "আগস্ট",
  "সেপ্টেম্বর", "অক্টোবর", "নভেম্বর", "ডিসেম্বর",
  "january", "february", "march", "april", "may", "june", "july", "august",
  "september", "october", "november", "december",
  "jan", "feb", "mar", "apr", "jun", "jul", "aug", "sep", "sept", "oct", "nov", "dec",
]);
const toLatinDigits = (w) => w.replace(/[০-৯]/g, (d) => "০১২৩৪৫৬৭৮৯".indexOf(d));
const isYear = (w) => /^(19|20)\d{2}$/.test(toLatinDigits(w));
const isDayNumber = (w) => {
  const n = Number(toLatinDigits(w));
  return /^\d{1,2}$/.test(toLatinDigits(w)) && n >= 1 && n <= 31;
};
const isMonthNumber = (w) => {
  const n = Number(toLatinDigits(w));
  return /^\d{1,2}$/.test(toLatinDigits(w)) && n >= 1 && n <= 12;
};

function stripDateTokens(words) {
  const drop = new Set();
  words.forEach((w, i) => {
    if (MONTHS.has(w)) {
      drop.add(i);
      if (i > 0 && isDayNumber(words[i - 1])) drop.add(i - 1); // ২৯ ডিসেম্বর
      if (i + 1 < words.length && isDayNumber(words[i + 1])) drop.add(i + 1); // December 29
    }
    if (isYear(w)) drop.add(i);
    // সংখ্যার তারিখ: ২৯ ১২ ২০২৬ (মূল লেখায় ২৯/১২/২০২৬)
    if (isDayNumber(w) && isMonthNumber(words[i + 1] || "") && isYear(words[i + 2] || "")) {
      drop.add(i); drop.add(i + 1); drop.add(i + 2);
    }
  });
  return words.filter((_, i) => !drop.has(i));
}

export function headlineTokens(title) {
  return new Set(
    stripDateTokens(normHeadline(title).split(" "))
      .filter((w) => w.length >= 2 && !STOPWORDS.has(w))
  );
}

/**
 * শব্দ-মিলের score। weights (শব্দ -> ওজন) দিলে IDF-ওজনযুক্ত হয়:
 * অনেক headline-এ ঘুরে আসা সাধারণ শব্দের (আজকের, বিরুদ্ধে, নিহত…) ওজন কম,
 * ঘটনা-নির্দিষ্ট শব্দের (নাম, জায়গা) ওজন বেশি।
 */
export function tokenSimilarity(a, b, weights = null) {
  if (!a.size || !b.size) return { score: 0, shared: [] };
  const shared = [...a].filter((w) => b.has(w));
  const weight = (w) => (weights && weights.get(w)) || 1;
  const sum = (set) => [...set].reduce((acc, w) => acc + weight(w), 0);
  const sharedWeight = shared.reduce((acc, w) => acc + weight(w), 0);
  const containment = sharedWeight / Math.min(sum(a), sum(b));
  const jaccard = sharedWeight / (sum(a) + sum(b) - sharedWeight);
  return { score: Math.max(containment * 0.85, jaccard), shared };
}

/**
 * একই ঘটনার cluster: ভিন্ন source, ৩৬ ঘণ্টার জানালা, অন্তত ৩টি অর্থবহ শব্দ মিল,
 * তার মধ্যে অন্তত ২টি ঘটনা-নির্দিষ্ট (কম headline-এ আসা) শব্দ, এবং
 * IDF-ওজনযুক্ত containment score >= 0.5। শুধু ২+ source-এর cluster ফেরত আসে।
 * তারিখের শব্দ headlineTokens-এই বাদ, তাই শুধু তারিখ/সাধারণ শব্দের মিলে
 * আলাদা ঘটনা (নামাজের সময়সূচি বনাম খেলার সময়সূচি) এক হয় না।
 */
export function buildClusters(stories, windowHours = LIMITS.clusterWindowHours) {
  const list = stories
    .filter((s) => s.publishedAt)
    .map((s) => ({ s, tokens: headlineTokens(s.title), t: Date.parse(s.publishedAt) }))
    .sort((a, b) => b.t - a.t);
  // IDF: যত বেশি headline-এ শব্দটা আছে, ঘটনা চেনাতে তার মূল্য তত কম
  const df = new Map();
  for (const e of list) for (const w of e.tokens) df.set(w, (df.get(w) || 0) + 1);
  const weights = new Map(
    [...df].map(([w, n]) => [w, Math.log(1 + list.length / n)])
  );
  const distinctiveMaxDf = Math.max(4, Math.ceil(list.length * 0.03));
  const parent = list.map((_, i) => i);
  const find = (i) => (parent[i] === i ? i : (parent[i] = find(parent[i])));
  const union = (i, j) => { parent[find(i)] = find(j); };

  for (let i = 0; i < list.length; i++) {
    for (let j = i + 1; j < list.length; j++) {
      if (list[i].t - list[j].t > windowHours * 3600_000) break; // সময় অনুযায়ী সাজানো
      if (list[i].s.sourceId === list[j].s.sourceId) continue;
      const { score, shared } = tokenSimilarity(list[i].tokens, list[j].tokens, weights);
      const distinctive = shared.filter((w) => df.get(w) <= distinctiveMaxDf).length;
      if (shared.length >= 3 && distinctive >= 2 && score >= 0.5) union(i, j);
    }
  }

  const groups = new Map();
  list.forEach((entry, i) => {
    const root = find(i);
    if (!groups.has(root)) groups.set(root, []);
    groups.get(root).push(entry);
  });

  const byId = new Map(stories.map((s) => [s.id, s]));
  const clusters = [];
  for (const group of groups.values()) {
    const sourceIds = new Set(group.map((g) => g.s.sourceId));
    if (group.length < 2 || sourceIds.size < 2) continue;
    const byTime = [...group].sort((a, b) => a.t - b.t);
    const storyIds = byTime.map((g) => g.s.id);
    const cluster = {
      id: "c_" + hashId(storyIds.slice().sort().join(",")),
      title: byTime[0].s.title, // সবার আগে যে পত্রিকা দিয়েছে তার headline
      storyIds,
      firstAt: byTime[0].s.publishedAt,
      latestAt: byTime[byTime.length - 1].s.publishedAt,
      sourceCount: sourceIds.size,
    };
    // যৌথ সামারি: সব পত্রিকার summary মিলিয়ে মিলের পয়েন্ট (summary.js)
    for (const id of storyIds) ensureStorySummary(byId.get(id));
    cluster.autoSummary = summarizeCluster(cluster, byId);
    clusters.push(cluster);
  }
  return clusters.sort((a, b) => String(b.latestAt).localeCompare(String(a.latestAt)));
}

/** তুলনা পাতার কাঁচা মিল-পার্থক্য তথ্য (ব্যাখ্যা অ্যাপ/admin করবে, এখানে শুধু তথ্য) */
export function clusterComparison(cluster, storiesById) {
  const stories = cluster.storyIds.map((id) => storiesById.get(id)).filter(Boolean)
    .sort((a, b) => String(a.publishedAt).localeCompare(String(b.publishedAt)));
  const tokenSets = stories.map((s) => headlineTokens(s.title));
  const commonWords = tokenSets.length
    ? [...tokenSets[0]].filter((w) => tokenSets.every((set) => set.has(w)))
    : [];
  const firstT = stories.length ? Date.parse(stories[0].publishedAt) : 0;
  return {
    id: cluster.id,
    title: cluster.title,
    firstAt: cluster.firstAt,
    latestAt: cluster.latestAt,
    sourceCount: new Set(stories.map((s) => s.sourceId)).size,
    commonWords,
    autoSummary: cluster.autoSummary || summarizeCluster(cluster, storiesById),
    timeline: stories.map((s, i) => ({
      storyId: s.id,
      sourceId: s.sourceId,
      sourceName: s.sourceName,
      headline: s.title,
      summary: s.summary,
      autoSummary: ensureStorySummary(s),
      imageUrl: s.imageUrl,
      url: s.url,
      publishedAt: s.publishedAt,
      minutesAfterFirst: Math.round((Date.parse(s.publishedAt) - firstT) / 60000),
      uniqueWords: [...tokenSets[i]].filter((w) => !commonWords.includes(w)),
      hasSummary: !!s.summary,
      hasImage: !!s.imageUrl,
    })),
  };
}
