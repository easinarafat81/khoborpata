// Ingestion: source থেকে fetch -> parse -> normalize; health রেকর্ড।
// Workers free CPU সীমা মাথায় রেখে: এক invocation-এ সব source নয় — shard ভাগ।
import { LIMITS, SOURCES, USER_AGENT } from "./config.js";
import { parseFeed, parseSitemap } from "./parse.js";
import { dedupe, normalizeItem, toDhakaISO } from "./normalize.js";

export async function fetchXml(url, fetchImpl = fetch) {
  const ctrl = new AbortController();
  const timer = setTimeout(() => ctrl.abort(), LIMITS.fetchTimeoutMs);
  try {
    const res = await fetchImpl(url, {
      headers: { "user-agent": USER_AGENT, accept: "application/rss+xml, application/atom+xml, application/xml, text/xml" },
      signal: ctrl.signal,
      redirect: "follow",
    });
    if (!res.ok) throw new Error(`HTTP ${res.status}`);
    const text = await res.text();
    // বড় XML কেটে নেওয়া হয় CPU বাঁচাতে; শেষের অসম্পূর্ণ item parser নিজেই বাদ দেয়
    return text.slice(0, LIMITS.maxXmlChars);
  } finally {
    clearTimeout(timer);
  }
}

/** এক source ingestion। ফেরত: {stories, health} — ব্যর্থ হলেও throw নয়, health-এ কারণ। */
export async function ingestSource(source, { fetchImpl = fetch, overrides = {} } = {}) {
  const startedAt = new Date().toISOString();
  const health = {
    sourceId: source.id, ok: false, itemCount: 0, error: null,
    lastAttemptAt: toDhakaISO(startedAt), lastSuccessAt: null, latestItemAt: null,
  };
  if (!source.enabled || !source.url) {
    health.error = source.url ? "disabled" : "url-null-todo";
    return { stories: [], health };
  }
  for (let attempt = 1; attempt <= 2; attempt++) {
  try {
    const xml = await fetchXml(source.url, fetchImpl);
    let items;
    if (source.type === "sitemap") {
      const parsed = parseSitemap(xml);
      if (parsed.index) throw new Error(`sitemap-index (${parsed.index.length} child) — child বেছে config-এ বসাতে হবে`);
      items = parsed.items;
    } else {
      items = parseFeed(xml);
    }
    const limit = source.own ? LIMITS.ownItems : LIMITS.perSourceItems;
    const stories = dedupe(
      items.slice(0, limit * 2).map((it) => normalizeItem(it, source, overrides))
        .filter((s) => s.title && s.url)
    ).slice(0, limit);
    health.ok = true;
    health.itemCount = stories.length;
    health.lastSuccessAt = health.lastAttemptAt;
    health.latestItemAt = stories.map((s) => s.publishedAt).filter(Boolean).sort().pop() || null;
    return { stories, health };
  } catch (err) {
    health.error = String(err && err.message ? err.message : err).slice(0, 200);
    if (attempt === 2 || /HTTP 4\d\d/.test(health.error)) return { stories: [], health };
    // timeout/সংযোগ ভুলে একবার retry (403-এর মতো নিষেধে নয়)
  }
  }
  return { stories: [], health };
}

/** Source-এর স্থির shard: id-র hash দিয়ে (audit #৩০)। তালিকার ক্রম বা
 *  অন্য source on/off হলে কোনো source-এর shard বদলায় না — আগে index
 *  দিয়ে ভাগ হতো বলে একটা source বন্ধ করলেই বাকিদের ভাগ সরে যেত। */
export function sourceShard(sourceId, totalShards = 3) {
  let h = 0x811c9dc5;
  const id = String(sourceId || "");
  for (let i = 0; i < id.length; i++)
    h = Math.imul(h ^ id.charCodeAt(i), 0x01000193) >>> 0;
  return h % totalShards;
}

/** Cron shard: enabled source-গুলোকে ভাগ করে একবারে এক ভাগ।
 *  cron প্রতি ১৫ মিনিট, ৩ shard => প্রতি source ~৪৫ মিনিটে একবার। */
export function shardSources(sources, shardIndex, totalShards = 3) {
  const want = ((shardIndex % totalShards) + totalShards) % totalShards;
  return sources.filter((s) => s.enabled && s.url)
    .filter((s) => sourceShard(s.id, totalShards) === want);
}

/** এখন কোন shard চলবে: epoch থেকে ১৫-মিনিটের খণ্ড গুনে ঘূর্ণন, তাই
 *  পরপর cron-এ ০,১,২,০,১,২… সমানভাবে ঘোরে (audit #৩০)। আগে
 *  মিনিট/১৫ % ৩ ছিল — ঘণ্টায় ০,১,২,০ হয়ে shard ০ দ্বিগুণ ঘন চলত। */
export function currentShard(now = new Date(), totalShards = 3) {
  return Math.floor(now.getTime() / (15 * 60_000)) % totalShards;
}

export async function ingestSources(sources, opts = {}) {
  const all = [], health = [];
  for (const source of sources) {
    const r = await ingestSource(source, opts);
    all.push(...r.stories);
    health.push(r.health);
  }
  return { stories: dedupe(all), health };
}

export const enabledSources = () => SOURCES.filter((s) => s.enabled && s.url);
