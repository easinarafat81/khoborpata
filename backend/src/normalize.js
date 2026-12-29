// Normalize: সময় (Asia/Dhaka ISO), বিভাগ mapping (১৫), জেলা চেনা (৬৪ জেলা
// + উপজেলা অভিধান), duplicate বাদ, একই ঘটনার cluster।
import { CATEGORY_IDS, DISTRICTS, LIMITS } from "./config.js";
import { DISTRICT_ALIASES, DISTRICT_SLUGS, UPAZILA_TO_DISTRICT } from "./districts.js";
import { stripHtml } from "./parse.js";
import {
  ensureStorySummary, stemWord, STOP_STEMS, storySummaryHash,
  summarizeCluster, summarizeStory,
} from "./summary.js";

/** যেকোনো feed তারিখ -> "2026-12-29T08:24:51+06:00" (Asia/Dhaka; বাংলাদেশে DST নেই) */
export function toDhakaISO(raw) {
  if (!raw) return null;
  // বাংলা অঙ্কে তারিখ এলেও parse হবে (২৯ ডিসেম্বর… জাতীয় feed তারিখ)
  let s = String(raw).trim()
    .replace(/[০-৯]/g, (d) => "০১২৩৪৫৬৭৮৯".indexOf(d));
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
  // বাক্যের সীমানায় কাটা আগে: অর্ধেক বাক্য + "…" সংরক্ষিত summary-তে
  // থাকলে সামারি তৈরির সময় সেই বাক্যটা বাদ পড়ে তথ্য হারায়।
  const lastSentenceEnd = Math.max(
    cut.lastIndexOf("।"), cut.lastIndexOf("?"), cut.lastIndexOf("!"));
  if (lastSentenceEnd >= max * 0.5) return cut.slice(0, lastSentenceEnd + 1).trim();
  const lastSpace = cut.lastIndexOf(" ");
  return (lastSpace > max * 0.6 ? cut.slice(0, lastSpace) : cut).trim() + "…";
}

/**
 * অনুচ্ছেদ-সংরক্ষণকারী truncate (নিজের লেখার bodyText): truncate()-এর মতো
 * সব whitespace এক space-এ গলিয়ে দেয় না — অনুচ্ছেদের ফাঁক (\n\n) থাকে,
 * যাতে native reader অনুচ্ছেদ ভাগ করতে পারে (audit #৩২)।
 * সীমা ছাড়ালে অনুচ্ছেদ > বাক্য > শব্দ সীমানায় কাটে।
 */
export function truncateParagraphs(text, max) {
  // stripHtml অনুচ্ছেদের শেষে একক \n দেয় (</p> -> \n); প্রতিটি লাইনই
  // একটা অনুচ্ছেদ ধরে \n\n দিয়ে জোড়া হয়, যাতে reader ভাগ করতে পারে
  const t = String(text || "")
    .replace(/\r\n?/g, "\n")
    .split("\n")
    .map((line) => line.replace(/[ \t]+/g, " ").trim())
    .filter(Boolean)
    .join("\n\n")
    .trim();
  if (t.length <= max) return t;
  const cut = t.slice(0, max);
  const lastPara = cut.lastIndexOf("\n\n");
  if (lastPara >= max * 0.5) return cut.slice(0, lastPara).trim();
  const lastSentenceEnd = Math.max(
    cut.lastIndexOf("।"), cut.lastIndexOf("?"), cut.lastIndexOf("!"));
  if (lastSentenceEnd >= max * 0.5) return cut.slice(0, lastSentenceEnd + 1).trim();
  const lastSpace = Math.max(cut.lastIndexOf(" "), cut.lastIndexOf("\n"));
  return (lastSpace > max * 0.6 ? cut.slice(0, lastSpace) : cut).trim() + "…";
}

// Caption/credit লাইন: "ছবি: …", "ডানদিকের ছবি: …", "ফাইল ছবি", "(ছবি: …, 
// Wikimedia Commons)", "Photo: …" — body/summary-তে এগুলো লেখার অংশ নয়,
// কার্ডে credit লেখা দেখা যেত (audit #৩২)। "ছবিটি ভাইরাল হয়েছে" জাতীয়
// আসল বাক্য বাদ নয় — শুধু caption-আকারের অংশ।
const CAPTION_START =
  /^(ডানদিকের|বাঁদিকের|বামদিকের|ওপরের|উপরের|নিচের|পাশের)?\s*(ফাইল|প্রতীকী|সংগৃহীত)?\s*ছবি\s*[:：-]|^(ছবির কৃতিত্ব|কৃতিত্ব|photo|image|credit)\s*[:：-]/i;

export function stripCaptions(text) {
  let t = String(text || "");
  // বন্ধনীর ভেতরের credit: (ছবি: রয়টার্স), (Photo: …), (…, Wikimedia Commons)
  t = t.replace(/\([^()]*?(ছবি\s*[:：]|photo\s*[:：]|wikimedia commons)[^()]*?\)/gi, " ");
  const paragraphs = t.split(/\n{2,}/).map((para) => {
    // অনুচ্ছেদের ভেতরে লাইন-ভিত্তিক caption লাইন বাদ; caption-এর পর একই
    // লাইনে আসল লেখা থাকলে লাইন ফেলা হয় না — নিচের বাক্য-ছাঁকনি সামলায়
    const lines = para.split("\n").filter((line) => {
      const l = line.trim();
      if (!CAPTION_START.test(l)) return true;
      const rest = l.split(/[।.!?]/).slice(1).join(" ").trim();
      return rest.length > 12;
    });
    let p = lines.join("\n").trim();
    // একই অনুচ্ছেদে caption বাক্য: "ডানদিকের ছবি: মসজিদটি। মূল লেখা…"
    // বাক্য ধরে ধরে caption-শুরু বাক্য ফেলা হয়; বাকি বাক্য অক্ষত।
    if (CAPTION_START.test(p) || /[।.!?]\s*(ডানদিকের|বাঁদিকের|বামদিকের)?\s*(ফাইল|প্রতীকী)?\s*ছবি\s*[:：]/.test(p)) {
      const sentences = p.match(/[^।.!?]+[।.!?]+|[^।.!?]+$/g) || [p];
      p = sentences.filter((s) => !CAPTION_START.test(s.trim())).join(" ").trim();
    }
    return p.replace(/[ \t]+/g, " ").trim();
  });
  return paragraphs.filter(Boolean).join("\n\n").trim();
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

// --- শব্দ-সীমানা মিল (audit #৩১) ---
// substring মিলে "দল" -> দলিল, "গান" -> গান্ধী, "import" -> important হয়ে
// যেত। এখন token ধরে মিল: token হয় হুবহু শব্দটা, নয়তো শব্দ+বিভক্তি
// (নোয়াখালীতে, বন্দরে, ক্রিকেটের, কাস্টমসের)। যুক্তাক্ষর/কার token-এর
// ভেতরেই থাকে (\p{M} ছাড়া বাংলা শব্দ ভেঙে যায়)।
const BN_SUFFIXES = new Set([
  "", "র", "এর", "তে", "এ", "ে", "য়", "য়ে", "কে", "দের", "গুলো", "গুলোর",
  "সহ", "থেকে", "দিয়ে", "ও", "ই", "টা", "টি", "খানা", "সমূহ", "বৃন্দ",
  "ায়", "ার", "াতে", "াকে", "ের", "েতে", "ীয়", "ী", "িক", "গণ", "জন", "া", "ি",
]);
export function wordTokens(text) {
  return String(text || "").normalize("NFC").toLowerCase()
    .split(/[^\p{L}\p{M}\p{N}]+/u).filter(Boolean);
}
function tokenMatchesTerm(token, term) {
  if (token === term) return true;
  if (/^[a-z0-9]+$/.test(term))
    return token === term + "s" || token === term + "es";
  return token.startsWith(term) && BN_SUFFIXES.has(token.slice(term.length));
}
const hasTerm = (tokens, term) => tokens.some((t) => tokenMatchesTerm(t, term));

// কাঁচা বিভাগ/URL path/শিরোনাম -> ১৫ বিভাগের একটি (audit #৬+#৩১)।
// নিয়ম:
// 1) Admin override সবার আগে।
// 2) শিরোনামে শক্তিশালী trade শব্দ (কাস্টমস/আমদানি/রপ্তানি/বন্দর/শুল্ক)
//    থাকলে trade-customs — raw category/path যাই বলুক। আগে raw "জাতীয়"/
//    "অর্থনীতি" মিলে গেলে trade বিভাগ সবসময় শূন্য থাকত।
//    বন্দরনগরীতে (চট্টগ্রামের ডাকনাম) বন্দর ধরা হয় না — token-সীমানা।
// 3) বাকিটা ওজনভিত্তিক scoring: raw বিভাগ x৩, URL path x২, শিরোনাম x১;
//    নির্দিষ্ট শব্দের ওজন ২-৩, সাধারণ শব্দের (টাকা/ঢাকা/ভিডিও/টাইগার) ১ —
//    একা সাধারণ শব্দে বিভাগ বদলায় না (সীমা ২), নির্দিষ্ট শব্দ জেতে।
const STRONG_TRADE_TERMS = ["কাস্টমস", "আমদানি", "রপ্তানি", "বন্দর", "শুল্ক",
  "customs", "import", "export"];
// [বিভাগ, [[শব্দ, ওজন], …]] — ক্রম tie-break-এও কাজ করে (আগেরটা আগে)
const CATEGORY_TERMS = [
  ["trade-customs", [["কাস্টমস", 3], ["আমদানি", 3], ["রপ্তানি", 3], ["বন্দর", 3],
    ["শুল্ক", 3], ["শুল্কায়ন", 3], ["আমদানিকারক", 3], ["রপ্তানিকারক", 3],
    ["কন্টেইনার", 2], ["customs", 3], ["import", 3], ["export", 3], ["trade", 2]]],
  ["sports", [["ক্রিকেট", 3], ["ফুটবল", 3], ["বিপিএল", 3], ["বিশ্বকাপ", 3], ["ক্রীড়া", 3],
    ["অলিম্পিক", 3], ["খেলা", 2], ["টাইগার", 1], ["গোল", 1],
    ["sports", 3], ["sport", 3], ["cricket", 3], ["football", 3]]],
  ["entertainment", [["বিনোদন", 3], ["সিনেমা", 3], ["চলচ্চিত্র", 3],
    ["অভিনেতা", 3], ["অভিনেত্রী", 3], ["নাটক", 2], ["গান", 2], ["তারকা", 1],
    ["entertainment", 3], ["showbiz", 3]]],
  ["technology", [["প্রযুক্তি", 3], ["সফটওয়্যার", 3], ["স্মার্টফোন", 3],
    ["টেলিকম", 3], ["মোবাইল", 2], ["ইন্টারনেট", 2], ["সিম", 2],
    ["বাংলালিংক", 2], ["গ্রামীণফোন", 2], ["ai", 2],
    ["technology", 3], ["tech", 3], ["telco", 2]]],
  ["education", [["শিক্ষা", 3], ["উচ্চশিক্ষা", 3], ["শিক্ষামন্ত্রী", 3],
    ["বিশ্ববিদ্যালয়", 3], ["শিক্ষার্থী", 3],
    ["এসএসসি", 3], ["এইচএসসি", 3], ["পাঠ্যবই", 3], ["স্কুল", 2], ["কলেজ", 2],
    ["পরীক্ষা", 2], ["ভর্তি", 2], ["মাদ্রাসা", 2], ["education", 3]]],
  ["jobs", [["চাকরি", 3], ["নিয়োগ", 3], ["চাকরিপ্রার্থী", 3],
    ["job", 3], ["jobs", 3], ["career", 3]]],
  ["health", [["স্বাস্থ্য", 3], ["স্বাস্থ্যমন্ত্রী", 3], ["ডেঙ্গু", 3],
    ["হাসপাতাল", 2], ["চিকিৎসা", 2],
    ["চিকিৎসক", 2], ["রোগ", 2], ["রোগী", 2], ["টিকা", 2], ["health", 3]]],
  ["religion", [["হজ", 3], ["ওয়াজ", 3], ["নামাজ", 3], ["কোরআন", 3],
    ["হাদিস", 3], ["ধর্ম", 2], ["ইসলাম", 2], ["মসজিদ", 2], ["রমজান", 2],
    ["ঈদ", 1], ["religion", 3], ["islam", 3]]],
  ["history-feature", [["ইতিহাস", 3], ["ফিচার", 2], ["মুক্তিযুদ্ধ", 2],
    ["ঐতিহ্য", 2], ["history", 3], ["feature", 2]]],
  ["video", [["ভিডিও", 1], ["video", 2]]],
  ["economy", [["অর্থনীতি", 3], ["অর্থনৈতিক", 3], ["অর্থমন্ত্রী", 3],
    ["বাণিজ্যমন্ত্রী", 3], ["শেয়ারবাজার", 3], ["মূল্যস্ফীতি", 3],
    ["বাজেট", 3], ["রেমিট্যান্স", 3], ["ব্যবসা", 2], ["বাণিজ্য", 2],
    ["ব্যাংক", 2], ["ব্যাংকিং", 2], ["বিনিয়োগ", 2], ["টাকা", 1],
    ["economy", 3], ["business", 3]]],
  ["international", [["আন্তর্জাতিক", 3], ["গাজা", 3], ["ইউক্রেন", 3],
    ["ইসরায়েল", 3], ["ফিলিস্তিন", 3], ["বিশ্ব", 2], ["যুক্তরাষ্ট্র", 2], ["যুক্তরাজ্য", 2],
    ["ট্রাম্প", 2],
    ["ভারত", 2], ["চীন", 2], ["রাশিয়া", 2], ["পাকিস্তান", 2],
    ["international", 3], ["world", 2]]],
  ["politics", [["রাজনীতি", 3], ["রাজনৈতিক", 3], ["নির্বাচন", 3],
    ["সংসদ", 3], ["বিএনপি", 3], ["জামায়াত", 3], ["এনসিপি", 3],
    ["স্বরাষ্ট্রমন্ত্রী", 3], ["সরকার", 2], ["মন্ত্রী", 2], ["দল", 2],
    ["পার্টি", 2], ["আওয়ামী", 2], ["লীগ", 1],
    ["politics", 3], ["bnp", 2], ["ncp", 2], ["awami", 2]]],
  ["district", [["জেলা", 2], ["সারাদেশ", 2], ["দেশজুড়ে", 2], ["উপজেলা", 2],
    ["গ্রাম", 1], ["district", 3], ["country", 2]]],
  ["national", [["জাতীয়", 1], ["বাংলাদেশ", 1], ["ঢাকা", 1],
    ["national", 1], ["bangladesh", 1], ["dhaka", 1]]],
];

export function mapCategory(rawCategories, url, title, overrides = {}, sourceId = null) {
  const rawList = (rawCategories || []).map((r) => String(r).trim()).filter(Boolean);
  const rawJoined = rawList.join(" | ");
  const rawTokens = wordTokens(rawJoined);
  for (const [raw, cat] of Object.entries(overrides || {})) {
    if (!raw || !CATEGORY_IDS.has(cat)) continue;
    // Admin override: কাঁচা বিভাগের সঙ্গে হুবহু (case-insensitive) বা
    // শব্দ-সীমানায় মিললেই — আগে substring ছিল বলে mapping "sports"
    // থাকলে "esports" বিভাগও sports হয়ে যেত।
    const key = raw.trim().toLowerCase();
    const keyTokens = wordTokens(key);
    if (rawList.some((r) => r.toLowerCase() === key) ||
        (keyTokens.length && keyTokens.every((t) => hasTerm(rawTokens, t))))
      return cat;
  }

  const titleTokens = wordTokens(title);
  if (STRONG_TRADE_TERMS.some((t) => hasTerm(titleTokens, t)))
    return "trade-customs";

  let path = "";
  try { path = decodeURIComponent(new URL(url).pathname); } catch { /* ignore */ }
  const sources = [
    [wordTokens(rawJoined), 3],
    [wordTokens(path), 2],
    [titleTokens, 1],
  ];
  let best = null; // {cat, score, maxWeight, order}
  CATEGORY_TERMS.forEach(([cat, terms], order) => {
    let score = 0, maxWeight = 0, genericBest = 0;
    for (const [tokens, multiplier] of sources)
      for (const [term, weight] of terms)
        if (hasTerm(tokens, term)) {
          // সাধারণ শব্দ (ওজন ১: জাতীয়/bangladesh/বাংলাদেশ) একাধিক
          // উৎসে জমে নির্দিষ্ট শব্দকে (ক্রিকেট) হারাতে পারবে না —
          // সবচেয়ে শক্তিশালী উৎসেরটাই একবার গোনা হয়
          if (weight === 1) genericBest = Math.max(genericBest, multiplier);
          else score += weight * multiplier;
          maxWeight = Math.max(maxWeight, weight);
        }
    score += genericBest;
    if (score < 2) return; // একা সাধারণ শব্দে (টাকা/ভিডিও) বিভাগ নয়
    if (!best || score > best.score ||
        (score === best.score && maxWeight > best.maxWeight))
      best = { cat, score, maxWeight, order };
  });
  const category = best ? best.cat : "national";
  // নিজের সাইটের পরিচয়ই বিভাগ (নিচে ownSourceCategory)
  return ownSourceCategory(sourceId, category);
}

// --- জেলা শনাক্ত (audit #৫) ---
// অগ্রাধিকার: শিরোনাম (জেলা/উপজেলা, সবচেয়ে আগের উল্লেখ) -> URL path
// (English slug বা বাংলা নাম) -> summary (dateline সাধারণত শুরুতে থাকে)।
// summary-তে অন্য জেলার উল্লেখ থাকলেও শিরোনামের জেলাই জেতে।
const PLACE_TO_DISTRICT = new Map([
  ...DISTRICTS.map((d) => [d, d]),
  ...Object.entries(DISTRICT_ALIASES),
  ...Object.entries(UPAZILA_TO_DISTRICT),
]);
// লম্বা নাম আগে: "কক্স বাজার" বনাম "বাজার" জাতীয় আংশিক মিল এড়াতে, আর
// একই জায়গায় দুটো মিললে নির্দিষ্টটা নিতে
const PLACES_BY_LENGTH = [...PLACE_TO_DISTRICT.entries()]
  .map(([place, district]) => ({ place, district, parts: wordTokens(place) }))
  .sort((a, b) => b.place.length - a.place.length);

function districtInText(text) {
  const tokens = wordTokens(text);
  if (!tokens.length) return null;
  // token অবস্থান অনুযায়ী সবচেয়ে আগের মিল; একই অবস্থানে লম্বা নাম আগে
  let best = null; // {index, length, district}
  for (const { place, district, parts } of PLACES_BY_LENGTH) {
    for (let i = 0; i + parts.length <= tokens.length; i++) {
      if (best && i > best.index) break;
      const hit = parts.every((part, j) =>
        j === parts.length - 1
          ? tokenMatchesTerm(tokens[i + j], part)
          : tokens[i + j] === part);
      if (hit && (!best || i < best.index ||
          (i === best.index && place.length > best.length)))
        best = { index: i, length: place.length, district };
    }
    if (best && best.index === 0) break;
  }
  return best ? best.district : null;
}

function districtInUrl(url) {
  let path = "";
  try { path = decodeURIComponent(new URL(url).pathname); } catch { return null; }
  const segments = path.toLowerCase().split("/").filter(Boolean);
  for (const seg of segments) {
    if (DISTRICT_SLUGS[seg]) return DISTRICT_SLUGS[seg];
    // slug-এর ভেতরে জেলা অংশ: "noakhali-news", "district-noakhali"
    for (const part of seg.split(/[-_]/))
      if (DISTRICT_SLUGS[part]) return DISTRICT_SLUGS[part];
  }
  return districtInText(path); // বাংলা জেলা/উপজেলা নাম path-এ থাকলে
}

export function detectDistrict(title, summary = "", url = "") {
  return districtInText(title) || districtInUrl(url) || districtInText(summary);
}

// নিজের সাইটের পরিচয়ই বিভাগ: প্রত্নালাপের লেখা ইতিহাস, আমদানি
// রপ্তানির লেখা trade-customs — শিরোনামে অন্য নির্দিষ্ট বিভাগের শব্দ
// থাকলে সেটাই থাকে, শুধু "national" (কিছুই মেলেনি) হলে fallback বসে।
function ownSourceCategory(sourceId, category) {
  if (category !== "national") return category;
  if (sourceId === "pratnalap") return "history-feature";
  if (sourceId === "amdaniroptani") return "trade-customs";
  return category;
}

/** parse করা item + source -> story record (seed/API আকার + অভ্যন্তরীণ rawCategory) */
export function normalizeItem(item, source, overrides = {}, { nowMs = Date.now() } = {}) {
  let publishedAt = toDhakaISO(item.publishedRaw);
  // ভবিষ্যতের তারিখ (feed-এর ঘড়ি এগিয়ে/ভুল timezone) খবরকে তালিকার
  // মাথায় আটকে রাখত — ৩০ মিনিটের বেশি এগিয়ে থাকলে এখনকার সময় ধরা হয়
  if (publishedAt && Date.parse(publishedAt) > nowMs + 30 * 60_000)
    publishedAt = toDhakaISO(new Date(nowMs).toISOString());
  // caption/credit ("ছবি:", "ডানদিকের ছবি…") summary/body কোনোটাতেই নয় (#৩২)
  const summaryText = stripCaptions(stripHtml(item.summaryRaw || ""));
  const own = !!source.own;
  // Copyright নিয়ম: বাইরের খবরে পুরো লেখা কখনো নয় — feed-এ এলেও summary ছোট করে কাটা।
  // summary না থাকলে পুরো লেখা থেকে শুধু প্রথম ~২৮০ অক্ষর কেটে summary (পুরো লেখা সংরক্ষণ নয়)
  const summary = truncate(
    summaryText || stripCaptions(stripHtml(item.bodyRaw || "")), LIMITS.summaryChars);
  // নিজের লেখা: অনুচ্ছেদ অক্ষত (truncate সব whitespace গলিয়ে দিত), caption
  // বাদ, আর body-র শুরুতে শিরোনামের হুবহু পুনরাবৃত্তি থাকলে সেটাও বাদ
  let ownBody = own ? stripCaptions(stripHtml(item.bodyRaw || "")) : "";
  if (ownBody) {
    const firstBreak = ownBody.indexOf("\n");
    const firstLine = (firstBreak === -1 ? ownBody : ownBody.slice(0, firstBreak)).trim();
    if (firstLine && firstLine === item.title.replace(/\s+/g, " ").trim())
      ownBody = ownBody.slice(firstBreak + 1).trim();
  }
  const bodyText = own
    ? truncateParagraphs(ownBody, LIMITS.ownBodyChars) || null
    : null;
  const story = {
    id: storyId(item.url),
    sourceId: source.id,
    sourceName: source.name,
    title: item.title.replace(/\s+/g, " ").trim(),
    summary,
    // http ছবি অ্যাপে cleartext বন্ধ থাকায় নীরবে আসে না; https করে
    // দিলে বেশিরভাগ প্রকাশকের ছবি আসে (না এলে placeholder-ই থাকবে)
    imageUrl: item.imageUrl ? item.imageUrl.replace(/^http:\/\//i, "https://") : null,
    url: canonicalUrl(item.url),
    publishedAt,
    category: mapCategory(item.categories, item.url, item.title, overrides, source.id),
    district: detectDistrict(item.title, summary, item.url),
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
// NFC জরুরি: য়/ড়/ঢ় precomposed রূপে এলে (কিছু feed-এ আসে) stemmer-এর
// য+় রূপের প্রত্যয় মেলে না — জেলা-রক্ষা ও শব্দ-মিল দুটোই ভাঙত
const normHeadline = (t) => String(t || "").normalize("NFC").toLowerCase().replace(/[^\p{L}\p{M}\p{N}]+/gu, " ").trim();

/**
 * খবরের ক্রম: নতুন আগে, তারিখহীন সবার শেষে, সমান সময়ে id অনুযায়ী
 * (pagination cursor স্থির রাখতে)। আগে String(null)="null" তারিখের
 * string-এর চেয়ে বড় বলে তারিখহীন খবর তালিকার মাথায় উঠে যেত।
 */
export function compareStoriesDesc(a, b) {
  const ta = a.publishedAt ? Date.parse(a.publishedAt) : NaN;
  const tb = b.publishedAt ? Date.parse(b.publishedAt) : NaN;
  if (Number.isFinite(ta) && Number.isFinite(tb) && ta !== tb) return tb - ta;
  if (Number.isFinite(ta) !== Number.isFinite(tb)) return Number.isFinite(ta) ? -1 : 1;
  return String(a.id).localeCompare(String(b.id));
}

/** Duplicate বাদ: একই URL, অথবা একই source-এ একই headline।
 *  ভিন্ন পত্রিকায় একই headline duplicate নয় — সেটা cluster-এর উপাদান, থাকে। */
export function dedupe(stories) {
  const seenUrl = new Set(), seenHeadline = new Set(), out = [];
  const sorted = [...stories].sort(compareStoriesDesc);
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
  "করে", "করেন", "করেছে", "করেছেন", "হলো", "হয়েছে", "হয়েছেন", "হবে", "আছে", "ছিল",
  "ছিলেন", "থেকে", "জন্য", "নিয়ে", "বলে", "বলেন", "বলেছেন", "জানিয়েছে", "জানিয়েছেন",
  "রয়েছে", "হচ্ছে", "চলছে", "যাচ্ছে", "আসছে", "করছে", "বলছে", "গেছে", "এসেছে",
  "পেয়েছে", "দিয়েছে", "নিয়েছে", "গেল", "এল", "থাকবে", "যাবে", "আসবে", "করবে",
  "এবং", "আর", "ও", "না", "কি", "কী", "এই", "সেই", "এক", "দুই", "আজ", "কাল", "পর",
  "মধ্যে", "সঙ্গে", "সাথে", "দিয়ে", "হয়ে", "যে", "তা", "তিনি", "তারা", "খবর", "বাংলাদেশ",
  "আজকের", "আজকে", "কারণে", "বিরুদ্ধে", "বিষয়ে", "সম্পর্কে",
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

/**
 * Headline token: তারিখ বাদ, stopword বাদ, বিভক্তি ছাঁটা stem
 * (ফেরির/ফেরিতে -> ফেরি, কুয়াশায়/কুয়াশার -> কুয়াশা)।
 * এক অঙ্কের সংখ্যাও থাকে ("নিহত ৭") — ঘটনার তথ্য।
 */
export function headlineTokens(title) {
  return new Set(
    stripDateTokens(normHeadline(title).split(" "))
      .filter((w) => w && !STOPWORDS.has(w))
      .map(stemWord)
      .filter((w) => (w.length >= 2 || /^[০-৯0-9]$/.test(w)) &&
        !STOPWORDS.has(w) && !STOP_STEMS.has(w))
  );
}

// ঘটনা-নির্দিষ্ট নয় এমন সাধারণ খবরের শব্দ (stem রূপে): মিলের হিসেবে
// থাকে, কিন্তু "distinctive" গণনায় নয় — নইলে আলাদা দুর্ঘটনা/আগুনের
// খবর শুধু নিহত/বন্ধ/শুরু মিলে এক cluster হয়ে যায়।
const GENERIC_TOKENS = new Set([
  "নিহত", "আহত", "বন্ধ", "চালু", "শুরু", "শেষ", "খেলা", "দাম", "জন",
  "মানুষ", "এলাকা", "ঘটনা", "তথ্য", "প্রাণ", "বেড়", "কম", "কমে", "বাড়",
  "হাজার", "লাখ", "কোটি", "টাকা", "শতাংশ", "দিন", "রাত", "সকাল",
  "বিকেল", "সন্ধ্যা", "নতুন", "বড়", "ছোট", "আবার", "এবার", "সব",
]);
const DISTRICT_TOKENS = new Set(DISTRICTS.map(stemWord));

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
  // score = IDF-ওজনযুক্ত containment। আগের containment*0.85 >= 0.5
  // নিয়মে ৭ শব্দের headline-এ ৪ শব্দ মিললেও (0.486) cluster হতো না —
  // একই ঘটনা ২ পত্রিকায় আটকে থাকার অন্যতম কারণ।
  return { score: containment, containment, jaccard, shared };
}

/**
 * একই ঘটনার cluster — কোনো source-সংখ্যার সীমা নেই: যত পত্রিকা একই
 * ঘটনা দিয়েছে সবাই এক cluster-এ আসতে পারে।
 *
 * পদ্ধতি (audit #৩৩): আগের union-find শৃঙ্খলে (A~B, B~C) A ও C আলাদা
 * ঘটনা হলেও এক cluster হয়ে যেত। এখন centroid-ভিত্তিক greedy মিল:
 * খবর পুরোনো থেকে নতুন ক্রমে আসে; প্রতিটি খবর বিদ্যমান cluster-গুলোর
 * centroid-এর (সদস্যদের headline শব্দের গড় উপস্থিতি) সঙ্গে মিলিয়ে
 * সবচেয়ে ভালো মিলের cluster-এ ঢোকে, নইলে নতুন cluster শুরু করে।
 * শুধু একজন সদস্যের সঙ্গে মিললেই হবে না — cluster-এর মূল শব্দের
 * (অন্তত এক-তৃতীয়াংশ সদস্যের headline-এ থাকা শব্দ) সঙ্গে মিলতে হবে
 * এবং score-এ প্রতিটি শব্দের ওজন সদস্যদের মধ্যে তার উপস্থিতির হার
 * অনুযায়ী, তাই শৃঙ্খল ধরে আলাদা ঘটনা ঢুকতে পারে না।
 *
 * স্থির id: cluster id = সবচেয়ে পুরোনো (প্রথম) সদস্য story-র id-র
 * hash। পরে সদস্য যোগ/বাদ হলেও id একই থাকে (আগে সদস্য তালিকার hash
 * ছিল — সদস্য বদলালেই id বদলে খোলা তুলনা পাতা/লিংক ভেঙে যেত)।
 * সীমা: সবচেয়ে পুরোনো সদস্যটাই যদি মুছে যায়/takedown হয়, পরের
 * rebuild-এ id পরের পুরোনো সদস্য অনুযায়ী বদলাবে — স্থায়ী registry
 * ছাড়া এড়ানো যায় না।
 *
 * মিলের নিয়ম (centroid-এর মূল শব্দের সঙ্গে):
 *   - মূল: অন্তত ৩ শব্দ মিল + অন্তত ২টি ঘটনা-নির্দিষ্ট শব্দ + score >= 0.38
 *   - লম্বা headline: অন্তত ৪ শব্দ মিল + অন্তত ১টি নির্দিষ্ট + score >= 0.32
 *   - ছোট headline: ২ শব্দ মিল, দুটোই নির্দিষ্ট + score >= 0.6
 *     (যেমন দুই পত্রিকার হুবহু "নামাজের সময়সূচি")
 * score = centroid containment: খবরের প্রতিটি শব্দ cluster-এর কত
 * অংশ সদস্যের headline-এ আছে তার গড় (IDF ওজন নয় — বড় ঘটনায়
 * ঘটনার শব্দই ঘন হয়ে IDF-তে নিজের মূল্য কমিয়ে ফেলত)।
 * নির্দিষ্ট = সাধারণ খবরের শব্দ নয় (GENERIC_TOKENS) এবং corpus-এ
 * অতিরিক্ত ঘন নয়।
 * সময়: খবর cluster-এর প্রথম সদস্যের windowHours-এর মধ্যে হতে হবে —
 * প্রতিদিনের একই শিরোনাম (নামাজের সময়সূচি) শৃঙ্খলে অনন্তকাল এক
 * cluster হয়ে থাকে না, ৪৮ ঘণ্টা পর নতুন cluster।
 * জেলা-রক্ষা: খবরে ও cluster-এ আলাদা আলাদা জেলা থাকলে দুর্বল মিলে
 * ঢোকা নয় (ঢাকার দুর্ঘটনা বনাম চট্টগ্রামের দুর্ঘটনা)।
 * তারিখের শব্দ headlineTokens-এই বাদ, তাই শুধু তারিখ/সাধারণ শব্দের
 * মিলে আলাদা ঘটনা (নামাজের সময়সূচি বনাম খেলার সময়সূচি) এক হয় না।
 */
export function buildClusters(stories, windowHours = LIMITS.clusterWindowHours) {
  const list = stories
    .filter((s) => s.publishedAt && Number.isFinite(Date.parse(s.publishedAt)))
    .map((s) => ({
      s,
      tokens: headlineTokens(s.title),
      t: Date.parse(s.publishedAt),
    }))
    // পুরোনো আগে: প্রথম সদস্যই cluster-এর anchor (স্থির id ও শিরোনাম);
    // সমান সময়ে id ক্রম — ফলাফল deterministic
    .sort((a, b) => a.t - b.t || String(a.s.id).localeCompare(String(b.s.id)));
  for (const e of list)
    e.districts = new Set([...e.tokens].filter((w) => DISTRICT_TOKENS.has(w)));
  // IDF: যত বেশি headline-এ শব্দটা আছে, ঘটনা চেনাতে তার মূল্য তত কম
  const df = new Map();
  for (const e of list) for (const w of e.tokens) df.set(w, (df.get(w) || 0) + 1);
  const distinctiveMaxDf = Math.max(12, Math.ceil(list.length * 0.06));
  const isDistinctive = (w) =>
    !GENERIC_TOKENS.has(w) && (df.get(w) || 0) <= distinctiveMaxDf;
  const windowMs = windowHours * 3600_000;

  // cluster অবস্থা: সদস্য, শব্দ->কয় সদস্যের headline-এ আছে, জেলার সেট
  const clusters = []; // {members:[entry], tokenCounts:Map, districts:Set, firstT}
  // Candidate ছাঁকনি: শব্দ -> cluster index-এর সেট (অতিরিক্ত ঘন শব্দ বাদ)
  const byToken = new Map();
  const indexCluster = (idx, tokens) => {
    for (const w of tokens) {
      if ((df.get(w) || 0) > 60) continue;
      if (!byToken.has(w)) byToken.set(w, new Set());
      byToken.get(w).add(idx);
    }
  };

  for (const entry of list) {
    if (!entry.tokens.size) continue;
    const candidateIdx = new Set();
    for (const w of entry.tokens)
      for (const idx of byToken.get(w) || []) candidateIdx.add(idx);

    let best = null; // {idx, score}
    for (const idx of candidateIdx) {
      const c = clusters[idx];
      if (entry.t - c.firstT > windowMs) continue;
      const n = c.members.length;
      // মূল শব্দ: অন্তত এক-তৃতীয়াংশ সদস্যের headline-এ আছে
      // (১-২ সদস্যের cluster-এ যেকোনো সদস্যের শব্দই মূল)
      const coreShared = [...entry.tokens].filter(
        (w) => (c.tokenCounts.get(w) || 0) * 3 >= n);
      if (coreShared.length < 2) continue;
      // centroid score: প্রতিটি শব্দ সদস্যদের কত অংশের headline-এ
      // আছে তার গড় — একজন সদস্যের বিশেষ শব্দ পুরো ওজন পায় না
      let covered = 0;
      for (const w of entry.tokens)
        covered += (c.tokenCounts.get(w) || 0) / n;
      const score = covered / entry.tokens.size;
      const distinctive = coreShared.filter(isDistinctive).length;
      const matches =
        (coreShared.length >= 3 && distinctive >= 2 && score >= 0.38) ||
        (coreShared.length >= 4 && distinctive >= 1 && score >= 0.32) ||
        (coreShared.length >= 2 && distinctive >= 2 && score >= 0.6 &&
          entry.tokens.size <= 5);
      if (!matches) continue;
      // জেলা-রক্ষা: দুই পক্ষেই জেলা আছে কিন্তু একটাও মেলে না —
      // খুব শক্ত মিল (৬+ মূল শব্দ, score >= 0.6) ছাড়া আলাদা ঘটনা।
      // (seed যাচাইয়ে চুয়াডাঙ্গা/কুমিল্লা/সিরাজগঞ্জের আলাদা কার্যালয়-
      // আগুনের খবর ছাঁচের শব্দ মিলে এক cluster হয়ে যাচ্ছিল।)
      if (entry.districts.size && c.districts.size &&
          ![...entry.districts].some((d) => c.districts.has(d)) &&
          !(coreShared.length >= 6 && score >= 0.6)) continue;
      if (!best || score > best.score ||
          (score === best.score && c.firstT < clusters[best.idx].firstT))
        best = { idx, score };
    }

    if (best) {
      const c = clusters[best.idx];
      c.members.push(entry);
      for (const w of entry.tokens)
        c.tokenCounts.set(w, (c.tokenCounts.get(w) || 0) + 1);
      for (const d of entry.districts) c.districts.add(d);
      indexCluster(best.idx, entry.tokens);
    } else {
      const idx = clusters.length;
      clusters.push({
        members: [entry],
        tokenCounts: new Map([...entry.tokens].map((w) => [w, 1])),
        districts: new Set(entry.districts),
        firstT: entry.t,
      });
      indexCluster(idx, entry.tokens);
    }
  }

  const byId = new Map(stories.map((s) => [s.id, s]));
  const out = [];
  for (const c of clusters) {
    const sourceIds = new Set(c.members.map((g) => g.s.sourceId));
    if (c.members.length < 2 || sourceIds.size < 2) continue;
    const byTime = c.members; // পুরোনো থেকে নতুন ক্রমেই ঢুকেছে
    const storyIds = byTime.map((g) => g.s.id);
    const cluster = {
      // স্থির id: প্রথম/সবচেয়ে পুরোনো সদস্য-ভিত্তিক (সদস্য বদলালেও এক)
      id: "c_" + hashId(byTime[0].s.id),
      title: byTime[0].s.title, // সবার আগে যে পত্রিকা দিয়েছে তার headline
      storyIds,
      firstAt: byTime[0].s.publishedAt,
      latestAt: byTime[byTime.length - 1].s.publishedAt,
      sourceCount: sourceIds.size,
    };
    // যৌথ সামারি: সব পত্রিকার summary মিলিয়ে মিলের পয়েন্ট (summary.js)
    for (const id of storyIds) ensureStorySummary(byId.get(id));
    cluster.autoSummary = summarizeCluster(cluster, byId);
    out.push(cluster);
  }
  return out.sort((a, b) => String(b.latestAt).localeCompare(String(a.latestAt)));
}

/** তুলনা পাতার কাঁচা মিল-পার্থক্য তথ্য (ব্যাখ্যা অ্যাপ/admin করবে, এখানে শুধু তথ্য) */
export function clusterComparison(cluster, storiesById) {
  const stories = cluster.storyIds.map((id) => storiesById.get(id)).filter(Boolean)
    .sort((a, b) => String(a.publishedAt).localeCompare(String(b.publishedAt)));
  const tokenSets = stories.map((s) => headlineTokens(s.title));
  // মিলের শব্দ: অন্তত অর্ধেক পত্রিকার headline-এ থাকা stem-রূপ শব্দ
  // (ছাড়াবে/ছাড়াতে একই stem বলে পার্থক্য নয়, audit #৩৩)। আগে সবার
  // headline-এ থাকা শব্দই মিল ছিল — অনেক পত্রিকা হলে প্রায়ই খালি।
  const wordCounts = new Map();
  for (const set of tokenSets)
    for (const w of set) wordCounts.set(w, (wordCounts.get(w) || 0) + 1);
  const commonWords = [...wordCounts]
    .filter(([, n]) => n * 2 >= tokenSets.length)
    .sort((a, b) => b[1] - a[1] || a[0].localeCompare(b[0]))
    .map(([w]) => w);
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
      // পার্থক্যের শব্দ: মিলের বাইরে, সাধারণ খবরের শব্দ (নিহত/বন্ধ…) বাদ —
      // ওগুলো ঘটনার পার্থক্য নয়, শব্দের ভিড় মাত্র
      uniqueWords: [...tokenSets[i]].filter(
        (w) => !commonWords.includes(w) && !GENERIC_TOKENS.has(w)),
      hasSummary: !!s.summary,
      hasImage: !!s.imageUrl,
    })),
  };
}
