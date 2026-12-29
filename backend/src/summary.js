// Auto summary pipeline — প্রতিটি খবরে "এক নজরে" সামারি।
//
// পদ্ধতি (default): extractive Bangla sentence-scoring। মূল লেখা থেকে বাক্য বেছে
// নেওয়া হয়, নতুন বাক্য বানানো হয় না — তাই সংখ্যা/নাম/তারিখ হুবহু থাকে।
//   - নিজের ৩ সাইট: পুরো bodyText থেকে।
//   - বাইরের পত্রিকা: শুধু feed-এর summary/description থেকে (normalize-এ ঠিক হয়
//     কোন text এখানে আসবে); পুরো লেখা scrape/feed-body থেকে সামারি নয়।
//   - তথ্য কম হলে সামারি ছোট + limited=true ("সীমিত তথ্যের ভিত্তিতে")।
//   - headline-এর পুনরাবৃত্তি ও duplicate বাক্য বাদ।
//
// ঐচ্ছিক উন্নত স্তর: Workers AI (env.AI binding)। admin toggle aiSummary
// (default OFF) চালু থাকলেই কেবল AI call হয়; quota শেষ/ব্যর্থ/সংখ্যা-অমিল
// হলে extractive fallback। Deploy ছাড়া AI চলবে না — local-এ আসল AI call
// পরীক্ষা করা যায়নি (binding নেই), শুধু mock দিয়ে fallback পথ পরীক্ষা করা।
// ফ্রি সীমা: Workers AI ১০,০০০ neurons/দিন (00:00 UTC reset; free plan-এ
// শেষ হলে error, বিল নয়)। মডেলের বাংলা মান deploy-এর পর যাচাই করতে হবে।
import { DISTRICTS } from "./config.js";

export const AI_SUMMARY_MODEL = "@cf/meta/llama-3.3-70b-instruct-fp8-fast";
// এক cron invocation / এক admin "all" regenerate-এ সর্বোচ্চ AI call —
// neurons বাঁচাতে; বাকিগুলো extractive।
export const AI_MAX_CALLS_PER_RUN = 5;
// দৈনিক কঠোর সীমা (v1.5.0): শুধু per-run সীমায় দিনে ৯৬ cron × ৫ =
// ৪৮০ call হতে পারত। মডেলের দর (Cloudflare docs, ২৯ ডিসেম্বর ২০২৬
// যাচাই): input ২৬,৬৬৮ + output ২,০৪,৮০৫ neurons/১০ লাখ token।
// আমাদের এক call ~১,০০০ input + ~৪০০ output token ≈ ১১০ neurons;
// দিনে ৬০ call ≈ ৬,৬০০ neurons — ফ্রি ১০,০০০/দিনের ভেতরে নিরাপদ।
// গণনা D1 meta-তে (ai_calls_<UTC তারিখ>), worker + admin দুটো পথেই।
export const AI_MAX_CALLS_PER_DAY = 60;
export const aiCallDayKey = (now = new Date()) =>
  `ai_calls_${now.toISOString().slice(0, 10)}`;

const STOPWORDS = new Set([
  "করে", "করেন", "করা", "করতে", "করেছে", "করেছেন", "হলো", "হয়েছে", "হয়েছেন", "হবে",
  "হয়", "আছে", "ছিল", "ছিলেন", "থেকে", "জন্য", "নিয়ে", "বলে", "বলেন", "বলেছেন",
  "এবং", "আর", "ও", "না", "কি", "কী", "এই", "সেই", "এক", "একটি", "দুই", "আজ", "কাল",
  "পর", "মধ্যে", "সঙ্গে", "সাথে", "দিয়ে", "হয়ে", "যে", "তা", "তিনি", "তারা", "তাঁর",
  "তার", "তাদের", "এ", "এর", "কে", "তে", "য়", "র", "খবর", "বাংলাদেশ", "হিসেবে",
  "কাছে", "উপর", "নিচে", "আগে", "পরে", "এখন", "তখন", "যখন", "কিন্তু", "তবে", "যদি",
  "নিজের", "নিজে", "সব", "সবার", "কোনো", "কোন", "যা", "যার", "যাকে", "এটা", "ওটা",
  "আমি", "আমরা", "আপনি", "তুমি", "সে", "তো", "ই", "ওই", "এইসব", "বা", "অথবা",
]);

const MONTHS = ["জানুয়ারি", "ফেব্রুয়ারি", "মার্চ", "এপ্রিল", "মে", "জুন", "জুলাই",
  "আগস্ট", "সেপ্টেম্বর", "অক্টোবর", "নভেম্বর", "ডিসেম্বর", "বৈশাখ", "জ্যৈষ্ঠ", "আষাঢ়",
  "শ্রাবণ", "ভাদ্র", "আশ্বিন", "কার্তিক", "অগ্রহায়ণ", "পৌষ", "মাঘ", "ফাল্গুন", "চৈত্র"];

// \p{M} জরুরি: বাংলা কার/মাত্রা combining mark — বাদ গেলে শব্দ ভেঙে যায়
export function normWords(text) {
  return String(text || "").normalize("NFC").toLowerCase()
    .replace(/[^\p{L}\p{M}\p{N}]+/gu, " ").trim().split(" ").filter(Boolean);
}

// বাংলা শব্দরূপ সহনশীলতা: সাধারণ বিভক্তি/প্রত্যয় ছাঁটা, যাতে
// ফেরি/ফেরির/ফেরিতে, কুয়াশা/কুয়াশায়/কুয়াশার, দৌলতদিয়া/দৌলতদিয়ায়/
// দৌলতদিয়ার একই token হয়। cluster (normalize.js) ও সামারির
// duplicate/headline-মিল — দুটোতেই এই একই stemmer। সাবধানি নিয়ম:
// শুধু বাংলা শব্দ, stem অন্তত ২ অক্ষর, সর্বোচ্চ ২ ধাপ (বেড়েছে->বেড়ে->বেড়)।
const STEM_SUFFIXES = [
  "দেরকে", "গুলোকে", "গুলোর", "গুলো", "গুলি", "খানাকে",
  "দের", "থেকে", "ছিলেন", "ছেন", "ছিল", "লেন", "বেন", "খানা", "খানি",
  // ক্রিয়ার রূপভেদ এক মূলে (audit #৩৩: ছাড়াবে/ছাড়াতে/ছাড়াচ্ছে/ছাড়িয়েছে
  // সবই ছাড়; পাঠাবে/পাঠাতে/পাঠালো/পাঠিয়েছে সবই পাঠ) — তুলনা পাতায়
  // এগুলো "পার্থক্য" হিসেবে দেখাত। লম্বা প্রত্যয় আগে, নইলে িয়েছে-র
  // ভেতরের য়েছে আগে মিলে ছাড়িয়েছে -> ছাড়ি হয়ে যায়।
  "াচ্ছেন", "াচ্ছে", "ায়েছেন", "ায়েছে", "িয়েছেন", "িয়েছে",
  "য়েছেন", "য়েছে", "চ্ছেন", "চ্ছে", "ালেন", "ালো", "াবেন", "াবে", "াতে",
  // "ের" = ে+র (জনের, ট্রাকের) — স্বতন্ত্র "এর" (এ+র) নয়, সেটা মিলতই না
  "তে", "কে", "রা", "ের", "য়ে", "ছে", "লো", "লাম", "বে", "টি", "টা", "য়", "ে", "র",
];
// তে-বিভক্তি নয়, শব্দেরই অংশ ত+ে (রাত+ে, হাত+ে); অনিয়মিত ক্রিয়া
// (নেবে/নিতে, দেবে/দিতে, যাবে/যেতে, হবে/হতে, পাবে/পেতে, খাবে/খেতে)
const STEM_EXCEPTIONS = {
  "রাতে": "রাত", "হাতে": "হাত", "ভাতে": "ভাত", "জাতে": "জাত",
  "নিতে": "নে", "দিতে": "দে", "যেতে": "যা", "হবে": "হয়", "হতে": "হয়",
  "পেতে": "পা", "খেতে": "খা",
};
export function stemWord(word) {
  let w = String(word || "");
  if (!/[\u0980-\u09FF]/.test(w)) {
    // ইংরেজি headline-এও রূপভেদ মেলানো (killed/killing, ferries/ferry);
    // সংখ্যা ও ছোট শব্দ অপরিবর্তিত
    if (/^[a-z]+$/.test(w)) {
      if (w.length > 5 && w.endsWith("ies")) return w.slice(0, -3) + "y";
      if (w.length > 6 && w.endsWith("ing")) return w.slice(0, -3);
      if (w.length > 5 && w.endsWith("ed")) return w.slice(0, -2);
      if (w.length > 5 && w.endsWith("es")) return w.slice(0, -2);
      if (w.length > 4 && w.endsWith("s") && !/(ss|us|is)$/.test(w))
        return w.slice(0, -1);
    }
    return w;
  }
  if (STEM_EXCEPTIONS[w]) return STEM_EXCEPTIONS[w];
  for (let step = 0; step < 2 && w.length >= 4; step++) {
    const suf = STEM_SUFFIXES.find((s) => {
      if (!w.endsWith(s) || w.length - s.length < 2) return false;
      // দ্বিতীয় ধাপে শুধু ে/য়ে (বেড়েছে->বেড়ে->বেড়, বলেছেন->বলে->বল);
      // নইলে সরকারকে->সরকার->সরকা জাতীয় অতিরিক্ত ছাঁটা হয়
      if (step === 1 && s !== "ে" && s !== "য়ে") return false;
      // কে-বিভক্তি শুধু ব্যঞ্জনের পরে (মানুষকে, সরকারকে); মাত্রা/়-এর
      // পরে ক শব্দের অংশ (দিকে->দিক, মহাসড়কে->মহাসড়ক, লোকে->লোক)
      if (s === "কে") {
        const before = w.charCodeAt(w.length - 3);
        if (!(before >= 0x0995 && before <= 0x09b9)) return false;
      }
      return true;
    });
    if (!suf) break;
    w = w.slice(0, -suf.length);
  }
  return w;
}

// stem করার পর যে রূপগুলো অর্থহীন/সাধারণ — token হিসেবেই বাদ
// (আজকের->আজক, কারণে->কারণ, বিরুদ্ধে->বিরুদ্ধ, বলেছেন->বল…)
export const STOP_STEMS = new Set([
  "আজক", "কারণ", "বিরুদ্ধ", "বিষয়", "সম্পর্ক", "বাংলাদেশ", "বল", "কর",
  "জানি", "জানা", "হয়", "রয়ে", "রয়", "থাক", "যা", "আস", "গে", "এসে",
  "পে", "দি", "নি", "উঠে", "নেমে", "হচ্", "যাচ্", "গি",
]);

const contentWords = (text) =>
  normWords(text)
    .filter((w) => w.length >= 2 && !STOPWORDS.has(w))
    .map(stemWord)
    .filter((w) => w.length >= 2 && !STOP_STEMS.has(w) && !STOPWORDS.has(w));

/**
 * বাংলা বাক্য ভাগ: দাঁড়ি (।), ?, !, … ও বাক্য-শেষের period।
 * দশমিক (২.৫), সংক্ষেপ (ড., মো., নং) ও ইংরেজি initial (U.S.) ভাঙা হয় না।
 */
export function splitSentences(text) {
  let t = String(text || "").replace(/\s+/g, " ").trim();
  if (!t) return [];
  const DOT = ""; // সুরক্ষিত period-এর placeholder
  t = t
    .replace(/([০-৯0-9])\.([০-৯0-9])/g, `$1${DOT}$2`)               // দশমিক/তারিখ
    .replace(/(^|\s)(ড|মো|মুহা|নং|পৃ|খ্রি|এম|বি|সি|কে|জে)\.(?=\s)/g, `$1$2${DOT}`)
    .replace(/\b([A-Za-z])\.(?=[A-Za-z]\.|\s+[A-Z])/g, `$1${DOT}`); // U.S. / J. Smith
  const parts = t.match(/[^।?!…]+[।?!…]+["'”’)]*|[^।?!…]+$/g) || [];
  return parts
    .map((p) => p.split(DOT).join(".").trim())
    .filter(Boolean);
}

// caption/credit/boilerplate বাক্য — সামারিতে যাবে না
const JUNK_RE = [
  /ছবি\s*[:：]/, /Wikimedia|CC BY|সংগৃহীত|ফাইল ছবি|প্রতীকী ছবি/i,
  /আরও পড়ুন|আরো পড়ুন|বিস্তারিত পড়ুন|ক্লিক করুন|শেয়ার করুন|সাবস্ক্রাইব|বিজ্ঞাপন/,
  /https?:\/\/|www\.|@[\w.-]+\.(com|net|org|bd)/i,
  /^(সূত্র|তথ্যসূত্র|ট্যাগ|লেখক|প্রতিবেদক)\s*[:：]/,
  /^(বামে|ডানে|বাম থেকে|ডান থেকে|উপরের ছবিতে|নিচের ছবিতে)\b/,
  /appeared first on/i, /^\]/,
];
const SPEAKER_RE = /^(নিরব|শাহিন|মোহন|ইলিয়াস|জহির|হাসান|জিসান)\s*[:：]/; // প্রত্নালাপ আড্ডা

function cleanSentence(raw) {
  let s = raw.replace(/\s+/g, " ").trim();
  s = s.replace(/^[০-৯0-9]{1,2}\s+(?=[\p{L}])/u, ""); // বিভাগ নম্বর "০১ শিরোনাম…"
  s = s.replace(/\s+([।?!,])/g, "$1");
  if (/(\.\.\.|…)\s*বিস্তারিত\s*[।?!]?$/.test(s))
    s = s.replace(/\s*(\.\.\.|…)\s*বিস্তারিত\s*[।?!]?$/, "।");
  return s;
}

// feed description প্রায়ই শেষ বাক্যে "…" দিয়ে কাটা থাকে। পুরো বাক্যটা
// ফেলে দিলে তথ্য হারায় (সামারি এক বাক্যে নেমে আসে), আবার অর্ধেক বাক্য
// দেখানোও ঠিক নয়। তাই: কাটা অংশের আগের লেখা ক্রিয়াপদে শেষ হওয়া
// সম্পূর্ণ বাক্য/উপবাক্য হলে সেটুকুই "।" দিয়ে রাখা হয়; নইলে বাদ।
const VERB_END_RE =
  /(য়েছে|য়েছেন|ছেন|ছে|লেন|লো|বেন|বে|এন|আছে|হয়|যায়নি|হয়নি|পারেনি|করেনি|বলেনি|আসেনি|ছিলেন|ছিল)$/;
function salvageTruncated(s) {
  if (!/(…|\.\.\.)\s*[।?!]?$/.test(s)) return s;
  const body = s.replace(/\s*(…|\.\.\.)\s*[।?!]?$/, "").trim();
  const lastWord = body.split(/\s+/).pop() || "";
  if (body.length >= 25 && VERB_END_RE.test(lastWord)) return body + "।";
  // শেষ উপবাক্য অসম্পূর্ণ হলেও আগের সম্পূর্ণ উপবাক্যটা রাখা যায়
  const cut = Math.max(
    body.lastIndexOf(", "), body.lastIndexOf(" এবং "),
    body.lastIndexOf(" কিন্তু "), body.lastIndexOf(" তবে "));
  if (cut >= 40 && cut >= body.length * 0.5) {
    const head = body.slice(0, cut).trim();
    if (VERB_END_RE.test(head.split(/\s+/).pop() || "")) return head + "।";
  }
  return s; // সত্যিই অর্ধেক বাক্য — isUsable বাদ দেবে
}

function isUsable(s) {
  if (s.length < 10) return false;
  if (normWords(s).length < 2) return false;
  if (/(…|\.\.\.)\s*[।?!]?$/.test(s)) return false; // কাটা/অসম্পূর্ণ বাক্য নয়
  if (JUNK_RE.some((re) => re.test(s))) return false;
  return true;
}

const containment = (a, b) => {
  if (!a.size || !b.size) return 0;
  let shared = 0;
  for (const w of a) if (b.has(w)) shared++;
  return shared / Math.min(a.size, b.size);
};

function scoreSentences(sentences, title, { crossSource = null } = {}) {
  const freq = new Map();
  const tokenSets = sentences.map((s) => new Set(contentWords(s)));
  for (const set of tokenSets)
    for (const w of set) freq.set(w, (freq.get(w) || 0) + 1);
  const headline = new Set(contentWords(title));
  const n = sentences.length;

  return sentences.map((s, i) => {
    const tokens = tokenSets[i];
    let score = 0;
    // শব্দ-ঘনত্ব: পুরো লেখায় বারবার আসা অর্থবহ শব্দ থাকলে ওজন
    let density = 0;
    for (const w of tokens) density += Math.log(1 + (freq.get(w) || 0));
    score += tokens.size ? density / Math.sqrt(tokens.size) : 0;
    // অবস্থান: শুরুর বাক্য (lead) বেশি গুরুত্বপূর্ণ
    score += 1.4 / (1 + i * 0.18) + (i < 3 ? 0.5 : 0);
    // headline-এর মূল শব্দ থাকলে প্রাসঙ্গিক
    if (headline.size) score += containment(tokens, headline) * 1.1;
    // সংখ্যা/তারিখ/টাকা/শতাংশ — মূল তথ্য
    const numbers = s.match(/[০-৯0-9]+(?:[.,][০-৯0-9]+)?%?/g) || [];
    score += Math.min(numbers.length, 4) * 0.45;
    if (MONTHS.some((m) => s.includes(m))) score += 0.4;
    if (/টাকা|শতাংশ|কোটি|লাখ|হাজার/.test(s)) score += 0.3;
    // নাম-ইঙ্গিত: উদ্ধৃতি, ইংরেজি নাম, জেলা
    if (/[‘“][^’”]{2,40}[’”]/.test(s)) score += 0.25;
    if (/\b[A-Z][a-z]{2,}\b/.test(s)) score += 0.2;
    if (DISTRICTS.some((d) => s.includes(d))) score += 0.25;
    // cluster: অন্য পত্রিকার লেখাতেও মেলা শব্দ = যৌথ/মিলের পয়েন্ট
    if (crossSource) {
      let shared = 0;
      for (const w of tokens) if ((crossSource.get(w) || 0) >= 2) shared++;
      score += tokens.size ? (shared / tokens.size) * 1.6 : 0;
    }
    // দৈর্ঘ্য: খুব ছোট/খুব লম্বা (table row) বাক্যে জরিমানা
    if (s.length < 35) score -= 0.5;
    if (s.length > 220) score -= (s.length - 220) / 55;
    if (s.length > 340) score -= 3; // table row / তালিকা গলে যাওয়া বাক্য
    if (numbers.length >= 6) score -= 1.5;
    if (/[?]$/.test(s)) score -= 1.4;         // প্রশ্ন/FAQ শিরোনাম
    if (/[!]$/.test(s)) score -= 0.4;
    if (SPEAKER_RE.test(s)) score -= 1.2;      // আড্ডা-সংলাপ
    void n;
    return { text: s, index: i, score, tokens };
  });
}

/** MMR বাছাই: বেশি score আগে, ইতিমধ্যে বাছা বাক্যের সঙ্গে মিল থাকলে জরিমানা। */
function pick(scored, count, already = []) {
  const chosen = [];
  const pool = [...scored];
  while (chosen.length < count && pool.length) {
    let best = null, bestVal = -Infinity;
    for (const cand of pool) {
      let redundancy = 0;
      for (const prev of [...already, ...chosen])
        redundancy = Math.max(redundancy, containment(cand.tokens, prev.tokens));
      const val = cand.score - redundancy * 2.2;
      if (val > bestVal) { bestVal = val; best = cand; }
    }
    chosen.push(best);
    pool.splice(pool.indexOf(best), 1);
  }
  return chosen;
}

const byPosition = (a, b) => a.index - b.index;

/**
 * মূল extractive সামারি।
 * @returns {{text:string, bullets:string[], limited:boolean, method:"extractive"}}
 */
export function summarizeText({ title = "", text = "", crossSource = null } = {}) {
  const input = String(text || "").trim();
  const headline = new Set(contentWords(title));
  const cleaned = splitSentences(input).map(cleanSentence).map(salvageTruncated);
  let sentences = cleaned.filter(isUsable);
  if (!sentences.length) {
    const truncated = cleaned.find((s) => s.length >= 25 &&
      /(…|\.\.\.)\s*[।?!]?$/.test(s) && !JUNK_RE.some((re) => re.test(s)));
    if (truncated)
      return { text: truncated, bullets: [], limited: true, method: "extractive" };
  }
  // headline হুবহু/প্রায় হুবহু পুনরাবৃত্তি বাদ — তবে সেটাই একমাত্র তথ্য
  // হলে খালি সামারির চেয়ে limited লেবেলসহ সেটাই থাকে (তথ্য ফেলা নয়)
  const nonHeadline = sentences.filter((s) => {
    const tokens = new Set(contentWords(s));
    return !(headline.size && containment(tokens, headline) >= 0.8 &&
      s.length <= String(title).length * 1.5);
  });
  if (nonHeadline.length) sentences = nonHeadline;
  // duplicate বাক্য বাদ (আগেরটা থাকে)। Jaccard মাপ: ছোট বাক্য বড় বাক্যের
  // ভেতরে থাকলেই duplicate নয় — বাড়তি তথ্যওয়ালা বাক্য টিকে যায়।
  const jaccard = (a, b) => {
    if (!a.size || !b.size) return 0;
    let shared = 0;
    for (const w of a) if (b.has(w)) shared++;
    return shared / (a.size + b.size - shared);
  };
  const kept = [];
  for (const s of sentences) {
    const tokens = new Set(contentWords(s));
    if (kept.some((k) => jaccard(tokens, k.tokens) >= 0.75)) continue;
    kept.push({ text: s, tokens });
  }
  sentences = kept.map((k) => k.text);

  if (!sentences.length)
    return { text: "", bullets: [], limited: true, method: "extractive" };

  const scored = scoreSentences(sentences, title, { crossSource });
  // তথ্য যতটা আছে পুরোটা ব্যবহার: ৬+ বাক্যে text ৩ + bullet ৩-৫,
  // ৫ বাক্যে text ২ + bullet ৩, কম হলে যত বাক্য ততটাই (text আগে ২)।
  const textCount = sentences.length >= 6 ? 3 : Math.min(2, sentences.length);
  const textPicks = pick(scored, textCount);
  const rest = scored.filter((s) => !textPicks.includes(s));
  // bullet-এ সংখ্যা/নাম-ওয়ালা বাক্য অগ্রাধিকার
  for (const s of rest)
    if (/[০-৯0-9]/.test(s.text)) s.score += 0.35;
  const bulletPicks = pick(rest, Math.min(5, rest.length), textPicks);

  const bullets = bulletPicks.sort(byPosition).map((s) => s.text);
  // limited = সত্যিই তথ্য কম (audit #৪২): আগে ৫ বাক্যের কম হলেই chip
  // আসত বলে প্রায় সব কার্ডেই "সীমিত তথ্যের ভিত্তিতে" থাকত, অর্থ হারাত।
  // এখন মোট বাছা বাক্য ৩-এর কম (বা খালি/কাটা excerpt — ওপরে) হলেই
  // limited; ৩-৪ বাক্যের পূর্ণাঙ্গ "এক নজরে"-তে chip নয়।
  const limited = textPicks.length + bullets.length < 3;
  return {
    text: textPicks.sort(byPosition).map((s) => s.text).join(" "),
    bullets,
    limited,
    method: "extractive",
  };
}

/** story-র সামারি-ইনপুট: নিজের হলে bodyText, বাইরের হলে শুধু summary। */
export function storySummaryInput(story) {
  if (!story) return "";
  return story.own ? (story.bodyText || story.summary || "") : (story.summary || "");
}

export function summarizeStory(story, inputOverride = null) {
  const input = inputOverride != null ? inputOverride : storySummaryInput(story);
  // CPU/সীমা: নিজের লম্বা লেখার প্রথম অংশই সামারির জন্য যথেষ্ট
  const capped = String(input || "").slice(0, story && story.own ? 14000 : 1600);
  return summarizeText({ title: story ? story.title : "", text: capped });
}

/** cluster যৌথ সামারি: সব পত্রিকার summary/autoSummary মিলিয়ে মিলের পয়েন্ট। */
export function summarizeCluster(cluster, storiesById) {
  const members = (cluster.storyIds || [])
    .map((id) => storiesById.get(id)).filter(Boolean);
  const parts = [];
  const crossSource = new Map(); // শব্দ -> কয়টি পত্রিকার লেখায় আছে
  for (const s of members) {
    const fromSummary = s.autoSummary
      ? [s.autoSummary.text, ...(s.autoSummary.bullets || [])].join(" ")
      : "";
    // নিজের খবরে summary caption-মেশানো হতে পারে — autoSummary-ই নেওয়া হয়;
    // বাইরের খবরে summary/autoSummary-এর লম্বাটা (দুটো নিলে duplicate বাক্য)
    const text = (s.own ? fromSummary
      : (fromSummary.length > (s.summary || "").length ? fromSummary : s.summary || "")).trim();
    if (text) parts.push(/[।?!…]$/.test(text) || /\.\.\.$/.test(text) ? text : text + "।");
    for (const w of new Set(contentWords(`${s.title} ${text}`)))
      crossSource.set(w, (crossSource.get(w) || 0) + 1);
  }
  // summary-হীন পত্রিকা (ঢাকা পোস্ট/যুগান্তর/TBS) cluster-এ থাকলে তাদের
  // headline-ই একমাত্র তথ্য — যৌথ সামারি খালি না রেখে আলাদা আলাদা
  // headline বাক্য হিসেবে যোগ হয় (বানানো তথ্য নয়, পত্রিকার নিজের
  // শিরোনাম; কোন পত্রিকা থেকে তা sources-এ থাকে)। তথ্য যথেষ্ট থাকলে
  // headline যোগ হয় না — পুনরাবৃত্তি এড়াতে।
  const sentenceCount = splitSentences(parts.join(" ")).length;
  if (sentenceCount < 3) {
    const seenTitles = new Set();
    for (const s of members) {
      const t = String(s.title || "").trim();
      if (!t || t === String(cluster.title || "").trim() || seenTitles.has(t)) continue;
      seenTitles.add(t);
      parts.push(/[।?!…]$/.test(t) ? t : t + "।");
    }
  }
  const joined = parts.join(" ");
  const summary = summarizeText({ title: cluster.title, text: joined, crossSource });
  summary.sources = [...new Set(members.map((s) => s.sourceName).filter(Boolean))];
  // sitemap পত্রিকার summary থাকে না — তারা cluster-এ থাকলেই যৌথ সামারি
  // limited নয়। অন্তত ২ পত্রিকার লেখা থেকে যথেষ্ট বাক্য এলে পূর্ণ সামারি;
  // মাত্র ১ পত্রিকার তথ্য হলে সেটা যৌথ নয়, limited।
  if (parts.length < 2) summary.limited = true;
  return summary;
}

export function ensureStorySummary(story) {
  if (story && !story.autoSummary) story.autoSummary = summarizeStory(story);
  return story ? story.autoSummary : null;
}

export function ensureClusterSummary(cluster, storiesById) {
  if (cluster && !cluster.autoSummary)
    cluster.autoSummary = summarizeCluster(cluster, storiesById);
  return cluster ? cluster.autoSummary : null;
}

/**
 * v1.5.0: বাইরের খবরের নিজের summary না থাকলে/পাতলা হলে একই ঘটনার
 * অন্য পত্রিকার তথ্য মিলিয়ে সামারি পূর্ণ করা। নিয়ম সৎ: শুধু cluster
 * সদস্যদের feed summary/headline থেকে বাক্য, কোন পত্রিকা থেকে তথ্য
 * এলো তা jointSources-এ, বানানো তথ্য নয়। নিজের সাইটে কখনো নয়
 * (পুরো লেখাই আছে), পূর্ণ সামারি থাকলেও নয়।
 */
export function enrichStorySummary(story, cluster, storiesById) {
  const base = ensureStorySummary(story);
  if (!story || story.own || !cluster || !base) return base;
  const baseCount = splitSentences(base.text).length + (base.bullets || []).length;
  if (!base.limited && baseCount >= 4) return base;
  const joint = ensureClusterSummary(cluster, storiesById);
  if (!joint || (!joint.text && !(joint.bullets || []).length)) return base;
  const headline = new Set(contentWords(story.title));
  const existing = [base.text, ...(base.bullets || [])].filter(Boolean);
  const existingTokens = existing.map((t) => new Set(contentWords(t)));
  const candidates = [
    ...splitSentences(joint.text),
    ...(joint.bullets || []),
  ].filter((s) => {
    const tokens = new Set(contentWords(s));
    if (!tokens.size) return false;
    // নিজের headline-এর পুনরাবৃত্তি নয়
    if (headline.size && containment(tokens, headline) >= 0.8 &&
      s.length <= String(story.title).length * 1.5) return false;
    return !existingTokens.some((t) => containment(tokens, t) >= 0.75);
  });
  if (!candidates.length) return base;
  const text = base.text || candidates.shift();
  const bullets = [...(base.bullets || [])];
  for (const c of candidates) {
    if (bullets.length >= 5) break;
    if (c !== text) bullets.push(c);
  }
  const total = splitSentences(text).length + bullets.length;
  return {
    text,
    bullets,
    // যৌথ তথ্যেও ৩ বাক্যের কম হলে সৎ "সীমিত তথ্য" নির্দেশ থাকেই
    limited: total < 3,
    method: `${base.method || "extractive"}+cluster`,
    jointSources: joint.sources ||
      [...new Set((cluster.storyIds || [])
        .map((id) => storiesById.get(id)?.sourceName).filter(Boolean))],
  };
}

/** ইনপুট বদলালে সামারি আবার তৈরি — hash মিললে cache-এরটাই থাকে। */
export function summaryHash(str) {
  let h1 = 0x811c9dc5, h2 = 0x01000193;
  const s = String(str || "");
  for (let i = 0; i < s.length; i++) {
    h1 = Math.imul(h1 ^ s.charCodeAt(i), 0x01000193) >>> 0;
    h2 = Math.imul(h2 + s.charCodeAt(i), 0x85ebca6b) >>> 0;
  }
  return h1.toString(16).padStart(8, "0") + h2.toString(16).padStart(8, "0");
}
// সামারি algorithm বদলালে version বাড়াতে হবে — hash বদলে গেলে পরের
// ingestion-এ D1-র পুরোনো cache সামারি নতুন নিয়মে আবার তৈরি হয়।
// v3: limited-এর সংজ্ঞা বদল (audit #৪২) + stemmer-এ ক্রিয়া/ইংরেজি রূপভেদ
// v4: cluster যৌথ সামারি দিয়ে summary-হীন খবর পূর্ণ করা (v1.5.0)
export const SUMMARY_VERSION = 4;
export const storySummaryHash = (story, inputOverride = null) =>
  summaryHash(`v${SUMMARY_VERSION}\n${story ? story.title : ""}\n${inputOverride != null ? inputOverride : storySummaryInput(story)}`);

// ---------- Workers AI ঐচ্ছিক স্তর (deploy + toggle ON ছাড়া চলবে না) ----------
const BN_DIGITS = "০১২৩৪৫৬৭৮৯";
const numbersIn = (text) =>
  new Set((String(text || "").match(/[০-৯0-9]+(?:[.,][০-৯0-9]+)?/g) || [])
    .map((n) => n.replace(/[০-৯]/g, (d) => String(BN_DIGITS.indexOf(d)))));

/**
 * AI সামারি চেষ্টা; যেকোনো ব্যর্থতায় null (caller extractive fallback নেবে)।
 * যাচাই: output-এর প্রতিটি সংখ্যা মূল লেখায় থাকতে হবে — বানানো সংখ্যা হলে বাতিল।
 */
export async function summarizeWithAI(env, { title = "", text = "", own = false } = {}) {
  if (!env || !env.AI || typeof env.AI.run !== "function") return null;
  const source = String(text || "").slice(0, own ? 6000 : 1600).trim();
  if (source.length < 200) return null; // সীমিত তথ্যে AI নয়, extractive-ই সৎ
  const model = env.AI_SUMMARY_MODEL || AI_SUMMARY_MODEL;
  let raw;
  try {
    const res = await env.AI.run(model, {
      messages: [
        { role: "system", content:
          "তুমি বাংলা নিউজ সামারি লেখো। শুধু দেওয়া লেখার তথ্য ব্যবহার করবে, নতুন তথ্য/সংখ্যা/নাম যোগ করবে না। সংখ্যা, নাম, তারিখ হুবহু রাখবে। শুধু JSON দেবে: {\"text\":\"২-৩ লাইনের সামারি\",\"bullets\":[\"মূল পয়েন্ট\",...]} — bullets ৩-৫টি।" },
        { role: "user", content: `শিরোনাম: ${title}\n\nলেখা:\n${source}` },
      ],
      max_tokens: 450, // output token-ই neurons-এর বড় অংশ — সীমা কড়া
      temperature: 0.2,
    });
    raw = res && (res.response || res.choices?.[0]?.message?.content || "");
  } catch {
    return null; // quota শেষ/মডেল ব্যর্থ — extractive fallback
  }
  try {
    const jsonText = String(raw).match(/\{[\s\S]*\}/)?.[0];
    if (!jsonText) return null;
    const parsed = JSON.parse(jsonText);
    const textOut = String(parsed.text || "").trim();
    const bullets = (Array.isArray(parsed.bullets) ? parsed.bullets : [])
      .map((b) => String(b || "").trim()).filter(Boolean).slice(0, 5);
    if (!textOut || textOut.length > 700 || bullets.length < 3) return null;
    if (bullets.some((b) => b.length > 300)) return null;
    const allowed = numbersIn(`${title} ${source}`);
    for (const n of numbersIn(`${textOut} ${bullets.join(" ")}`))
      if (!allowed.has(n)) return null; // বানানো সংখ্যা — বাতিল
    return { text: textOut, bullets, limited: false, method: "workers-ai" };
  } catch {
    return null;
  }
}

/** toggle ON + binding থাকলে AI, নাহলে/ব্যর্থ হলে extractive। */
export async function summarizeStorySmart(env, aiEnabled, story, inputOverride = null) {
  const extractive = summarizeStory(story, inputOverride);
  if (!aiEnabled || extractive.limited) return { summary: extractive, aiUsed: false };
  const input = inputOverride != null ? inputOverride : storySummaryInput(story);
  const ai = await summarizeWithAI(env, { title: story.title, text: input, own: !!story.own });
  return ai ? { summary: ai, aiUsed: true } : { summary: extractive, aiUsed: false };
}
