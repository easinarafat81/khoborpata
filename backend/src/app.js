// API + Admin router — Worker ও local Node dev server দুটোতেই একই logic।
// state: {configVersion, sources[], stories[], clusters[], breakingPinId,
//         categoryMappings{}, pushQueue[], health{sourceId:health},
//         appUpdate{versionCode,versionName,apkUrl,notes,mandatory}}
// store.persist(state, change) দিয়ে admin বদল সংরক্ষিত হয় (D1 বা memory)।
import { CATEGORIES, CATEGORY_IDS, DEFAULT_APP_UPDATE, DISTRICTS, normalizeAppUpdate } from "./config.js";
import { clusterComparison, compareStoriesDesc, mapCategory, toDhakaISO } from "./normalize.js";
import {
  AI_MAX_CALLS_PER_DAY, AI_MAX_CALLS_PER_RUN, aiCallDayKey,
  enrichStorySummary, ensureClusterSummary, ensureStorySummary,
  storySummaryHash, summarizeCluster, summarizeStorySmart,
} from "./summary.js";
import { ADMIN_HTML } from "./admin-page.js";
import { normalizeDistrictName } from "./districts.js";

// CORS (audit #৩৪): public API শুধু পড়ার, কোনো credential/cookie নেই,
// খবর headline+summary+link — তাই public GET-এ "*" রাখা যুক্তিসংগত
// (native app-এর CORS লাগে না, কিন্তু ওয়েব থেকে পড়া আটকানোর কারণ
// নেই; সংবেদনশীল তথ্যও নেই)। Admin route-এ CORS একদম নয়: admin পাতা
// same-origin, cross-origin browser admin response পড়তেই পারবে না।
const json = (data, status = 200, extra = {}, { cors = true } = {}) =>
  new Response(JSON.stringify(data), {
    status,
    headers: {
      "content-type": "application/json; charset=utf-8",
      "x-content-type-options": "nosniff",
      ...(cors ? { "access-control-allow-origin": "*" } : {}),
      ...extra,
    },
  });
const adminJson = (data, status = 200, extra = {}) =>
  json(data, status, { "cache-control": "no-store", ...extra }, { cors: false });

// --- ETag / If-None-Match (audit #২৯) ---
// আগে ETag পাঠানো হলেও If-None-Match মানা হতো না — প্রতি poll-এ পুরো
// body যেত। এখন public GET-এ বিষয়বস্তুর hash-ই ETag (generatedAt বাদ —
// ওটা প্রতি request-এ বদলায়, বিষয়বস্তু বদলায় না); মিললে 304, body নেই।
function hashString(str) {
  let h1 = 0x811c9dc5, h2 = 0x01000193;
  for (let i = 0; i < str.length; i++) {
    h1 = Math.imul(h1 ^ str.charCodeAt(i), 0x01000193) >>> 0;
    h2 = Math.imul(h2 + str.charCodeAt(i), 0x85ebca6b) >>> 0;
  }
  return h1.toString(16).padStart(8, "0") + h2.toString(16).padStart(8, "0");
}

function etagMatches(request, etag) {
  const header = request.headers.get("if-none-match");
  if (!header) return false;
  const bare = etag.replace(/^W\//, "");
  return header.split(",").some((part) => {
    const v = part.trim().replace(/^W\//, "");
    return v === "*" || v === bare;
  });
}

function jsonWithEtag(request, data, extra = {}) {
  const { generatedAt, ...stable } = data || {};
  const etag = `"${hashString(JSON.stringify(stable))}"`;
  const headers = { etag, "cache-control": "public, max-age=60", ...extra };
  if (etagMatches(request, etag))
    return new Response(null, {
      status: 304,
      headers: { "access-control-allow-origin": "*", ...headers },
    });
  return json(data, 200, headers);
}

// --- Constant-time token তুলনা (audit #৩৪) ---
// সাধারণ !== তুলনায় মিলের দৈর্ঘ্য অনুযায়ী সময় বদলায়; এখানে পুরো
// দৈর্ঘ্য ঘুরে XOR জমা হয়, মাঝপথে থামা নয়।
export function constantTimeEqual(a, b) {
  const x = String(a || ""), y = String(b || "");
  let diff = x.length ^ y.length;
  const n = Math.max(x.length, y.length);
  for (let i = 0; i < n; i++)
    diff |= (x.charCodeAt(i % Math.max(1, x.length)) || 0) ^
            (y.charCodeAt(i % Math.max(1, y.length)) || 0);
  return diff === 0 && x.length > 0;
}

// --- Admin rate limit (audit #৩৪) ---
// IP-ভিত্তিক in-memory সীমা: ৫ মিনিটে ১০টি ভুল token চেষ্টা বা মোট
// ৬০০ admin request ছাড়ালে 429। সৎ সীমা: এটা প্রতি Worker isolate-এর
// memory-তে থাকে — isolate বদলালে/নতুন isolate এলে হিসাব শূন্য থেকে
// শুরু হয়, আর অনেক IP থেকে আক্রমণ এতে আটকায় না। KV দিয়ে করলে
// eventual consistency + লেখার quota-র কারণে আরও দুর্বল হতো। আসল
// সুরক্ষা শক্ত ADMIN_TOKEN + constant-time তুলনা; কঠোর সীমা চাইলে
// Cloudflare dashboard-এ /api/admin/* পথে Rate Limiting rule বসাতে
// হবে (deploy-এর বাইরের সিদ্ধান্ত, README-তে লেখা আছে)।
export function createAdminRateLimiter({
  windowMs = 5 * 60_000, maxFailures = 10, maxRequests = 600,
} = {}) {
  const buckets = new Map(); // ip -> {failures:[ts], requests:[ts]}
  const prune = (arr, now) => {
    while (arr.length && now - arr[0] >= windowMs) arr.shift();
    return arr;
  };
  const bucket = (ip) => {
    if (!buckets.has(ip)) {
      // memory সীমা: অনেক IP এলে পুরোনো bucket ফেলে দেওয়া হয়
      if (buckets.size >= 5000) buckets.delete(buckets.keys().next().value);
      buckets.set(ip, { failures: [], requests: [] });
    }
    return buckets.get(ip);
  };
  return {
    /** request গুনে সীমা ছাড়ালে {blocked:true, retryAfterSec} */
    check(ip, now = Date.now()) {
      const b = bucket(ip);
      prune(b.failures, now);
      prune(b.requests, now);
      b.requests.push(now);
      const over = b.failures.length >= maxFailures
        ? b.failures[0] : b.requests.length > maxRequests ? b.requests[0] : null;
      if (over == null) return { blocked: false };
      return { blocked: true,
        retryAfterSec: Math.max(1, Math.ceil((over + windowMs - now) / 1000)) };
    },
    recordFailure(ip, now = Date.now()) {
      prune(bucket(ip).failures, now).push(now);
    },
    recordSuccess(ip) {
      const b = buckets.get(ip);
      if (b) b.failures = [];
    },
  };
}
const defaultAdminRateLimiter = createAdminRateLimiter();
function clientIp(request) {
  return request.headers.get("cf-connecting-ip") ||
    (request.headers.get("x-forwarded-for") || "").split(",")[0].trim() ||
    "unknown";
}

// --- Search বাংলা রূপভেদ normalization (audit #৪২) ---
// query ও খবরের লেখা দুই দিকেই একই fold: য়/য, ং/ঙ, ড়/ড, ঢ়/ঢ, ণ/ন,
// ী/ি, ূ/ু, চন্দ্রবিন্দু বাদ, বাংলা/ইংরেজি অঙ্ক এক, ZWJ/ZWNJ বাদ।
// ফলে "বাঙলা" লিখলেও "বাংলা", "হয়" লিখলেও "হয" বানানের খবর মেলে।
export function foldSearchText(text) {
  return String(text || "")
    .normalize("NFC")
    .toLowerCase()
    .replace(/[\u200c\u200d]/g, "")
    .replace(/য়/g, "য").replace(/ড়/g, "ড").replace(/ঢ়/g, "ঢ")
    .replace(/ং/g, "ঙ").replace(/ণ/g, "ন")
    .replace(/ী/g, "ি").replace(/ূ/g, "ু")
    .replace(/ঁ/g, "")
    .replace(/[০-৯]/g, (d) => "০১২৩৪৫৬৭৮৯".indexOf(d));
}

// --- Pagination cursor (audit #৪২) ---
// before=<cursor>: আগের পাতার শেষ খবরের (publishedAt, id) অবস্থান;
// নতুন খবর ঢুকলেও পাতা সরে না (offset-এ সরে)। offset-ও চলে
// (সহজ client-এর জন্য), দুটো থাকলে cursor জেতে। Response-এ
// total/limit/offset/hasMore/nextCursor থাকে।
function encodeCursor(story) {
  const raw = JSON.stringify({ p: story.publishedAt || null, i: story.id });
  const bytes = new TextEncoder().encode(raw);
  let bin = "";
  for (const b of bytes) bin += String.fromCharCode(b);
  return btoa(bin).replace(/\+/g, "-").replace(/\//g, "_").replace(/=+$/, "");
}
function decodeCursor(value) {
  try {
    const b64 = String(value).replace(/-/g, "+").replace(/_/g, "/");
    const bin = atob(b64 + "=".repeat((4 - (b64.length % 4)) % 4));
    const bytes = Uint8Array.from(bin, (c) => c.charCodeAt(0));
    const parsed = JSON.parse(new TextDecoder().decode(bytes));
    if (!parsed || typeof parsed.i !== "string" || !parsed.i ||
        parsed.i.length > 100 ||
        (parsed.p !== null && !Number.isFinite(Date.parse(parsed.p))))
      return null;
    return { publishedAt: parsed.p, id: parsed.i };
  } catch {
    return null;
  }
}
/** ফেরত {page, error} — page: {items,total,limit,offset,hasMore,nextCursor} */
function paginate(list, url, limit) {
  const before = url.searchParams.get("before");
  const offsetRaw = url.searchParams.get("offset");
  let start = 0;
  if (before) {
    const cursor = decodeCursor(before);
    if (!cursor) return { error: "bad-cursor" };
    start = list.findIndex((s) => compareStoriesDesc(s, cursor) > 0);
    if (start === -1) start = list.length;
  } else if (offsetRaw !== null && offsetRaw !== "") {
    if (!/^\d+$/.test(offsetRaw)) return { error: "bad-offset" };
    start = Math.min(parseInt(offsetRaw, 10), 100_000);
  }
  const items = list.slice(start, start + limit);
  const hasMore = start + items.length < list.length;
  return { page: {
    items, total: list.length, limit, offset: start, hasMore,
    nextCursor: hasMore && items.length ? encodeCursor(items[items.length - 1]) : null,
  } };
}
const pageFields = (page) => ({
  total: page.total, limit: page.limit, offset: page.offset,
  hasMore: page.hasMore, nextCursor: page.nextCursor,
});

// --- Source health-এর সৎ অবস্থা (audit #৪২, #১৮/#২২ backend দিক) ---
// ok=true শুধু সত্যিই খবর আসছে এমন source-এ। বন্ধ/URL-হীন/কখনো
// চলেনি/ব্যর্থ/০-item/বাসি — প্রতিটার আলাদা status, যাতে অ্যাপ মৃত বা
// বন্ধ source স্বাভাবিকের মতো না দেখায়। itemCount = শেষ ingestion-এ
// পাওয়া খবর; storyCount (আলাদা field) = এখন DB-তে দৃশ্যমান খবর।
export function sourceHealthView(source, health, nowMs = Date.now()) {
  const h = health || {};
  const base = {
    ok: false, status: "never-run",
    itemCount: h.itemCount || 0,
    lastSuccessAt: h.lastSuccessAt || null,
    lastAttemptAt: h.lastAttemptAt || null,
    latestItemAt: h.latestItemAt || null,
    error: null,
  };
  if (!source.enabled)
    return { ...base, status: source.url ? "disabled" : "url-todo" };
  if (!source.url) return { ...base, status: "url-todo" };
  if (!h.lastAttemptAt && !h.lastSuccessAt) return base;
  const failedLast = h.error && h.error !== "no-items" &&
    (!h.lastSuccessAt || String(h.lastAttemptAt || "") > String(h.lastSuccessAt));
  if (failedLast) return { ...base, status: "error", error: h.error };
  if (!h.itemCount)
    return { ...base, status: "empty", error: h.error || "no-items" };
  // cron প্রতি source ~৪৫ মিনিটে; ৪ ঘণ্টা সফল না হলে বাসি/মৃত ধরা হয়
  if (!h.lastSuccessAt || nowMs - Date.parse(h.lastSuccessAt) > 4 * 3600_000)
    return { ...base, status: "stale", error: h.error || null };
  return { ...base, ok: true, status: "ok" };
}

// --- হালকা route (audit #২৯) ---
// /admin পাতা, OPTIONS, অজানা route-এর 404, ভুল বিভাগ, q-ছাড়া search —
// এগুলোর জন্য D1 থেকে পুরো state (শত শত story bodyTextসহ) টানার দরকার
// নেই। Worker এই যাচাইয়ে state load এড়ায়; handleRequest state=null
// পেলেও এই route-গুলো ঠিকমতো উত্তর দেয়।
const PUBLIC_GET_ROUTES = [
  /^\/api\/config$/, /^\/api\/app-update$/, /^\/api\/home$/,
  /^\/api\/latest$/, /^\/api\/categories\/[\w-]+$/,
  /^\/api\/story\/[\w-]+$/, /^\/api\/cluster\/[\w-]+$/,
  /^\/api\/sources$/, /^\/api\/search$/, /^\/$/,
];
export function isLightRequest(request) {
  const url = new URL(request.url);
  const path = url.pathname.replace(/\/$/, "") || "/";
  const rawMethod = request.method.toUpperCase();
  const method = rawMethod === "HEAD" ? "GET" : rawMethod;
  if (method === "OPTIONS") return true;
  if (method === "GET" && path === "/admin") return true;
  if (path.startsWith("/api/admin/")) return false; // auth + state লাগে
  if (method !== "GET") return true; // public route-এ GET ছাড়া 404-ই হবে
  const cat = path.match(/^\/api\/categories\/([\w-]+)$/);
  if (cat && !CATEGORY_IDS.has(cat[1])) return true;
  if (path === "/api/search" && !(url.searchParams.get("q") || "").trim())
    return true;
  return !PUBLIC_GET_ROUTES.some((re) => re.test(path));
}

export function publicStory(s, { full = false, cluster = null, byId = null } = {}) {
  return {
    id: s.id, sourceId: s.sourceId, sourceName: s.sourceName, title: s.title,
    summary: s.summary || "", imageUrl: s.imageUrl || null, url: s.url,
    publishedAt: s.publishedAt, category: s.category, district: s.district || null,
    own: !!s.own,
    // autoSummary: {text, bullets[], limited, method} — পুরোনো state-এ না থাকলে এখানেই তৈরি
    // summary-হীন/পাতলা খবরে cluster যৌথ তথ্য মেশানো (v1.5.0)
    autoSummary: cluster && byId ? enrichStorySummary(s, cluster, byId) : ensureStorySummary(s),
    // বাইরের খবরে bodyText সবসময় null; নিজের লেখা শুধু story detail-এ পুরো
    bodyText: s.own && full ? s.bodyText || null : null,
  };
}

// Home feed-এর হালকা story: ধীর নেটে (2.5KB/s) পুরো summary/autoSummary
// পাঠালে timeout হয়। কার্ডের জন্য যতটুকু লাগে ততটুকুই; পুরো লেখা
// /api/story/:id-তে। bodyText home-এ কখনো নয়।
export function slimStory(s, cluster = null, byId = null) {
  // বাক্যের সীমানায় কাটা: home payload-এ অর্ধেক বাক্য + "…" গেলে
  // অ্যাপে সামারি অসম্পূর্ণ/ভুল দেখায়। সীমার মধ্যে যতগুলো সম্পূর্ণ
  // বাক্য ধরে ততগুলো; প্রথম বাক্যটাই সীমার বড় হলে সেটা পুরোটাই
  // যায় (সঠিকতা আগে, আকার পরে — বাক্য নিজেই সীমিত দৈর্ঘ্যের)।
  const cut = (t, n) => {
    const v = String(t || "").trim();
    if (v.length <= n) return v;
    const head = v.slice(0, n);
    const lastEnd = Math.max(head.lastIndexOf("।"), head.lastIndexOf("?"), head.lastIndexOf("!"));
    if (lastEnd >= n * 0.4) return head.slice(0, lastEnd + 1).trim();
    const firstEnd = Math.min(
      ...["।", "?", "!"].map((c) => {
        const i = v.indexOf(c);
        return i === -1 ? Infinity : i;
      }));
    if (Number.isFinite(firstEnd) && firstEnd < 700) return v.slice(0, firstEnd + 1).trim();
    const lastSpace = head.lastIndexOf(" ");
    return (lastSpace > n * 0.6 ? head.slice(0, lastSpace) : head).trimEnd() + "…";
  };
  const a = cluster && byId ? enrichStorySummary(s, cluster, byId) : ensureStorySummary(s);
  return {
    id: s.id, sourceId: s.sourceId, sourceName: s.sourceName, title: s.title,
    summary: cut(s.summary, 180), imageUrl: s.imageUrl || null, url: s.url,
    publishedAt: s.publishedAt, category: s.category, district: s.district || null,
    own: !!s.own,
    autoSummary: a ? {
      text: cut(a.text, 420),
      bullets: (a.bullets || []).slice(0, 4).map((b) => cut(b, 200)),
      limited: !!a.limited, method: a.method || "extractive",
      ...(a.jointSources ? { jointSources: a.jointSources } : {}),
    } : null,
    bodyText: null,
  };
}

function visibleStories(state) {
  const enabled = new Set(state.sources.filter((s) => s.enabled).map((s) => s.id));
  return state.stories
    .filter((s) => enabled.has(s.sourceId) && !s.takenDown)
    .sort(compareStoriesDesc);
}

function visibleClusters(state, stories) {
  const byId = new Map(stories.map((s) => [s.id, s]));
  return state.clusters
    .map((c) => {
      const storyIds = c.storyIds.filter((id) => byId.has(id))
        .sort((a, b) => compareStoriesDesc(byId.get(b), byId.get(a)));
      if (storyIds.length < 2) return null;
      const members = storyIds.map((id) => byId.get(id));
      return {
        ...c,
        storyIds,
        // anchor (প্রথম সদস্য) takedown/source-off হলে তার headline
        // শিরোনামে থাকবে না — সবচেয়ে পুরোনো দৃশ্যমান সদস্যেরটা বসে
        title: byId.has(c.storyIds[0]) ? c.title : members[0].title,
        firstAt: members[0].publishedAt,
        latestAt: members[members.length - 1].publishedAt,
        sourceCount: new Set(members.map((m) => m.sourceId)).size,
        // সদস্য বাদ গেলে cache সামারি বাতিল — আবার তৈরি হবে
        autoSummary: storyIds.length === c.storyIds.length ? c.autoSummary : null,
      };
    })
    .filter(Boolean);
}

/** দৃশ্যমান খবরের সংখ্যা বিভাগ ও source অনুযায়ী (chip/কার্ডের আসল সংখ্যা) */
function storyCounts(state) {
  const enabled = new Set(state.sources.filter((s) => s.enabled).map((s) => s.id));
  const byCategory = {}, bySource = {};
  for (const s of state.stories) {
    if (!enabled.has(s.sourceId) || s.takenDown) continue;
    byCategory[s.category] = (byCategory[s.category] || 0) + 1;
    bySource[s.sourceId] = (bySource[s.sourceId] || 0) + 1;
  }
  return { byCategory, bySource };
}

/** Public source আকার: health অবস্থা + দৃশ্যমান খবরের সংখ্যাসহ (#১৮/#২২) */
function sourceView(state, source, counts, nowMs = Date.now()) {
  return {
    id: source.id, name: source.name, type: source.type,
    own: !!source.own, enabled: !!source.enabled,
    storyCount: counts.bySource[source.id] || 0,
    health: sourceHealthView(source, (state.health || {})[source.id], nowMs),
  };
}

// পুরোনো state-এ appUpdate না থাকলে/ভাঙা থাকলে default (apkUrl null = update নেই)
function publicAppUpdate(state) {
  const r = normalizeAppUpdate(state.appUpdate || {});
  return r.ok ? r.value : { ...DEFAULT_APP_UPDATE };
}

// সর্বশেষ ingestion সময়: health-এর lastSuccessAt-গুলোর সর্বোচ্চ (+ স্পষ্ট
// state.lastIngestionAt থাকলে সেটাও)। কোনো ingestion না হলে null — বানানো নয়।
function ingestionTimes(state) {
  const health = Object.values(state.health || {});
  const maxOf = (vals) => vals.filter((v) => typeof v === "string" && v).sort().pop() || null;
  return {
    lastIngestionAt: maxOf([state.lastIngestionAt, ...health.map((h) => h && h.lastSuccessAt)]),
    lastIngestionAttemptAt: maxOf(health.map((h) => h && h.lastAttemptAt)),
  };
}

export async function handleRequest(request, state, env = {}, store = { persist: async () => {} }) {
  // HEAD = GET-এর header, body ছাড়া (monitor/uptime check-এর জন্য)
  if (request.method.toUpperCase() === "HEAD") {
    const getRequest = new Request(request.url, { method: "GET", headers: request.headers });
    const res = await handleRequestInner(getRequest, state, env, store);
    return new Response(null, { status: res.status, headers: res.headers });
  }
  return handleRequestInner(request, state, env, store);
}

async function handleRequestInner(request, state, env = {}, store = { persist: async () => {} }) {
  const url = new URL(request.url);
  const path = url.pathname.replace(/\/$/, "") || "/";
  const method = request.method.toUpperCase();
  if (method === "OPTIONS") {
    // Admin route-এ CORS preflight-এর অনুমতি নেই (ওপরে CORS মন্তব্য)
    if (path.startsWith("/api/admin/"))
      return adminJson({ error: "cors-not-allowed" }, 403);
    return new Response(null, { headers: { "access-control-allow-origin": "*", "access-control-allow-headers": "authorization,content-type", "access-control-allow-methods": "GET,POST,DELETE,OPTIONS" } });
  }

  // হালকা route: state ছাড়াই উত্তর (Worker D1 load এড়ায়, audit #২৯)
  if (isLightRequest(request)) {
    if (method === "GET" && path === "/admin")
      return new Response(ADMIN_HTML, { headers: {
        "content-type": "text/html; charset=utf-8",
        "cache-control": "no-store",
        "x-content-type-options": "nosniff",
        "content-security-policy":
          "default-src 'none'; script-src 'unsafe-inline'; style-src 'unsafe-inline'; connect-src 'self'; base-uri 'none'; form-action 'none'",
      } });
    const lightCat = path.match(/^\/api\/categories\/([\w-]+)$/);
    if (method === "GET" && lightCat && !CATEGORY_IDS.has(lightCat[1]))
      return json({ error: "unknown-category" }, 404);
    if (method === "GET" && path === "/api/search")
      return json({ error: "q-required" }, 400);
    return json({ error: "not-found", path }, 404);
  }
  if (!state) return json({ error: "state-unavailable" }, 503);

  // ভারী visible হিসাব শুধু যে route-এ লাগে সেখানেই (config/sources/
  // admin-এ নয়) — একবার হিসাব করে cache
  let visibleCache = null;
  const visible = () => {
    if (!visibleCache) {
      const stories = visibleStories(state);
      const clusters = visibleClusters(state, stories);
      const clusterByStory = new Map();
      for (const c of clusters) for (const id of c.storyIds) clusterByStory.set(id, c);
      visibleCache = {
        stories,
        byId: new Map(stories.map((x) => [x.id, x])),
        clusters, clusterByStory,
      };
    }
    return visibleCache;
  };
  const limit = Math.min(100, Math.max(1, parseInt(url.searchParams.get("limit") || "30", 10) || 30));

  // ---------- Public API ----------
  if (method === "GET" && path === "/api/config") {
    const counts = storyCounts(state);
    return jsonWithEtag(request, {
      configVersion: state.configVersion,
      generatedAt: toDhakaISO(new Date().toISOString()),
      // বিভাগের আসল খবর-সংখ্যা (শূন্য বিভাগও count:0সহ থাকে, #১৮)
      categories: CATEGORIES.map((c) => ({ ...c, count: counts.byCategory[c.id] || 0 })),
      districts: DISTRICTS,
      // health অবস্থা + storyCountসহ — মৃত/বন্ধ source অ্যাপ দেখাতে পারবে (#২২)
      sources: state.sources.map((src) => sourceView(state, src, counts)),
      breakingPinId: state.breakingPinId || null,
      // categoryMappings admin-এর অভ্যন্তরীণ তথ্য — public config-এ নয়
      aiSummary: !!state.aiSummary, // Workers AI সামারি toggle (default off)
      // Seed/data তারিখ নির্দেশ (#৪২): dataAsOf = খবর কতটা টাটকা
      // (শেষ সফল ingestion), seedGeneratedAt = seed data হলে তার
      // তৈরির সময় (live ingestion data-তে null) — অ্যাপ পুরোনো seed
      // খবরকে টাটকা বলে দেখাবে না
      dataAsOf: ingestionTimes(state).lastIngestionAt,
      seedGeneratedAt: state.seedGeneratedAt || null,
      // auto-refresh/config sync: configVersion বদলালে config আবার টানতে হবে;
      // lastIngestionAt দেখে অ্যাপ বুঝবে খবর কতটা টাটকা (null = এখনো ingestion হয়নি)
      ...ingestionTimes(state),
      // একই sync-এ update manifest-ও (canonical route /api/app-update)
      appUpdate: publicAppUpdate(state),
    });
  }

  // App update manifest: {versionCode, versionName, apkUrl, notes, mandatory}
  // + configVersion। apkUrl null হলে update নেই (version যাই হোক)।
  // Admin manifest বদলালে configVersion বাড়ে — তাই /api/config poll করা
  // অ্যাপ বদল টের পেয়ে এই route আবার দেখলেই update পাবে।
  if (method === "GET" && path === "/api/app-update") {
    return jsonWithEtag(request,
      { ...publicAppUpdate(state), configVersion: state.configVersion });
  }

  if (method === "GET" && path === "/api/home") {
    const { stories, byId, clusters } = visible();
    const pinned = state.breakingPinId ? byId.get(state.breakingPinId) : null;
    const bigCluster = clusters.find((c) => (c.sourceCount || c.storyIds.length) >= 3);
    const breaking = pinned || (bigCluster ? byId.get(bigCluster.storyIds[bigCluster.storyIds.length - 1]) : stories[0] || null);
    const counts = storyCounts(state);
    // অ্যাপের Feed schema-ই (generatedAt/sources/stories/clusters) — আগে
    // latest/ownLatest ছিল, অ্যাপ stories না পেয়ে সফল response ফেলে
    // "অফলাইন তথ্য" দেখাত। একই story দুবার নয় (union), সব slim।
    const homeClusters = clusters.slice(0, 10);
    const union = new Map();
    const addStory = (s) => { if (s && !union.has(s.id)) union.set(s.id, s); };
    addStory(breaking);
    stories.slice(0, 20).forEach(addStory);
    stories.filter((s) => s.own).slice(0, 10).forEach(addStory);
    homeClusters.forEach((c) => c.storyIds.forEach((id) => addStory(byId.get(id))));
    return jsonWithEtag(request, {
      configVersion: state.configVersion,
      generatedAt: toDhakaISO(new Date().toISOString()),
      // খবর কতটা টাটকা + seed হলে তার তারিখ (#৪২) — generatedAt শুধু
      // এই response তৈরির সময়, খবরের বয়স নয়
      dataAsOf: ingestionTimes(state).lastIngestionAt,
      seedGeneratedAt: state.seedGeneratedAt || null,
      // health অবস্থা + storyCountসহ সব source, বন্ধগুলোসহ (#১৮/#২২)
      sources: state.sources.map((src) => sourceView(state, src, counts)),
      breakingId: breaking ? breaking.id : null,
      // pin করা ব্রেকিং কিনা — পুরোনো pin-এ অ্যাপ "ব্রেকিং" লেবেল
      // দেবে কিনা নিজে বিচার করতে পারবে
      breakingPinned: !!(pinned && breaking && pinned.id === breaking.id),
      stories: [...union.values()].sort(compareStoriesDesc)
        .map((s) => slimStory(s, visible().clusterByStory.get(s.id), byId)),
      clusters: homeClusters.map((c) => ({
        id: c.id, title: c.title, storyIds: c.storyIds, firstAt: c.firstAt, latestAt: c.latestAt,
        sourceCount: c.sourceCount,
        sources: [...new Set(c.storyIds.map((id) => byId.get(id)?.sourceName).filter(Boolean))],
        autoSummary: ensureClusterSummary(c, byId),
      })),
      categories: CATEGORIES.map((c) => ({ ...c, count: counts.byCategory[c.id] || 0 })),
    });
  }

  // সর্বশেষ খবর; filter: source, district (একরূপ বানান — "রাঙামাটি"
  // পাঠালেও "রাঙ্গামাটি" মিলবে), category। limit সর্বোচ্চ ১০০,
  // pagination before=<cursor> (বা offset) — response-এ nextCursor।
  if (method === "GET" && path === "/api/latest") {
    const source = url.searchParams.get("source");
    const districtRaw = url.searchParams.get("district");
    const district = districtRaw ? normalizeDistrictName(districtRaw) : null;
    const category = url.searchParams.get("category");
    if (category && !CATEGORY_IDS.has(category))
      return json({ error: "unknown-category" }, 404);
    if (source && !state.sources.some((src) => src.id === source))
      return json({ error: "unknown-source" }, 404);
    let list = visible().stories;
    if (source) list = list.filter((s) => s.sourceId === source);
    if (district) list = list.filter((s) => s.district === district);
    if (category) list = list.filter((s) => s.category === category);
    const { page, error } = paginate(list, url, limit);
    if (error) return json({ error }, 400);
    return jsonWithEtag(request, {
      configVersion: state.configVersion,
      ...pageFields(page),
      filters: { source: source || null, district, category: category || null },
      stories: page.items.map((s) => publicStory(s, { cluster: visible().clusterByStory.get(s.id), byId: visible().byId })),
    });
  }

  const catMatch = path.match(/^\/api\/categories\/([\w-]+)$/);
  if (method === "GET" && catMatch) {
    if (!CATEGORY_IDS.has(catMatch[1])) return json({ error: "unknown-category" }, 404);
    const list = visible().stories.filter((s) => s.category === catMatch[1]);
    const { page, error } = paginate(list, url, limit);
    if (error) return json({ error }, 400);
    return jsonWithEtag(request, {
      category: { ...CATEGORIES.find((c) => c.id === catMatch[1]), count: list.length },
      ...pageFields(page),
      stories: page.items.map((s) => publicStory(s, { cluster: visible().clusterByStory.get(s.id), byId: visible().byId })),
    });
  }

  const storyMatch = path.match(/^\/api\/story\/([\w-]+)$/);
  if (method === "GET" && storyMatch) {
    const { byId, clusters } = visible();
    const s = byId.get(storyMatch[1]);
    if (!s) return json({ error: "story-not-found" }, 404);
    const cluster = clusters.find((c) => c.storyIds.includes(s.id));
    const sameIds = new Set(cluster ? cluster.storyIds : []);
    // সম্পর্কিত: একই জেলা আগে, তারপর একই বিভাগ; cluster সদস্য বাদ
    const related = visible().stories
      .filter((x) => x.id !== s.id && !sameIds.has(x.id) &&
        ((s.district && x.district === s.district) || x.category === s.category))
      .sort((a, b) => ((b.district === s.district) - (a.district === s.district)) ||
        compareStoriesDesc(a, b))
      .slice(0, 5);
    return jsonWithEtag(request, {
      story: publicStory(s, { full: true, cluster, byId }),
      clusterId: cluster ? cluster.id : null,
      clusterSummary: cluster ? ensureClusterSummary(cluster, byId) : null,
      sameEvent: cluster
        ? cluster.storyIds.filter((id) => id !== s.id)
            .map((id) => publicStory(byId.get(id), { cluster, byId }))
        : [],
      related: related.map((x) => publicStory(x,
        { cluster: visible().clusterByStory.get(x.id), byId })),
    });
  }

  const clusterMatch = path.match(/^\/api\/cluster\/([\w-]+)$/);
  if (method === "GET" && clusterMatch) {
    const { byId, clusters } = visible();
    const c = clusters.find((x) => x.id === clusterMatch[1]);
    if (!c) return json({ error: "cluster-not-found" }, 404);
    return jsonWithEtag(request, { comparison: clusterComparison(c, byId) });
  }

  if (method === "GET" && path === "/api/sources") {
    const counts = storyCounts(state);
    return jsonWithEtag(request, {
      // বন্ধ/মৃত source-ও health.statusসহ থাকে — health কখনো null নয় (#৪২)
      sources: state.sources.map((src) => sourceView(state, src, counts)),
    });
  }

  if (method === "GET" && path === "/api/search") {
    const q = (url.searchParams.get("q") || "").trim().slice(0, 200);
    if (!q) return json({ error: "q-required" }, 400);
    // বাংলা রূপভেদ fold দুই দিকেই; একাধিক শব্দে সবকটাই মিলতে হবে
    // (AND); খোঁজা হয় headline/summary/autoSummary/source/জেলায়
    const terms = foldSearchText(q).split(/\s+/).filter(Boolean);
    const list = visible().stories.filter((s) => {
      const haystack = foldSearchText(
        `${s.title} ${s.summary || ""} ${s.autoSummary ? s.autoSummary.text : ""} ` +
        `${s.sourceName || ""} ${s.district || ""}`);
      return terms.every((t) => haystack.includes(t));
    });
    const { page, error } = paginate(list, url, limit);
    if (error) return json({ error }, 400);
    return jsonWithEtag(request, {
      q, ...pageFields(page),
      stories: page.items.map((s) => publicStory(s, { cluster: visible().clusterByStory.get(s.id), byId: visible().byId })),
    });
  }

  // ---------- Admin ---------- (/admin পাতা ওপরে হালকা route-এ)
  if (path.startsWith("/api/admin/")) {
    if (!env.ADMIN_TOKEN) return adminJson({ error: "admin-token-not-configured" }, 503);
    // Rate limit (audit #৩৪): IP-ভিত্তিক in-memory — সৎ সীমা ওপরে
    // createAdminRateLimiter-এর মন্তব্যে। Test-এ আলাদা limiter দেওয়া যায়।
    const limiter = env.__adminRateLimiter || defaultAdminRateLimiter;
    const ip = clientIp(request);
    const gate = limiter.check(ip);
    if (gate.blocked)
      return adminJson({ error: "rate-limited", retryAfterSec: gate.retryAfterSec },
        429, { "retry-after": String(gate.retryAfterSec) });
    const auth = request.headers.get("authorization") || "";
    const presented = auth.startsWith("Bearer ") ? auth.slice(7) : "";
    if (!constantTimeEqual(presented, env.ADMIN_TOKEN)) {
      limiter.recordFailure(ip);
      return adminJson({ error: "unauthorized" }, 401);
    }
    limiter.recordSuccess(ip);

    if (method === "GET" && path === "/api/admin/state") {
      const counts = storyCounts(state);
      return adminJson({
        configVersion: state.configVersion,
        categories: CATEGORIES.map((c) => ({ ...c, count: counts.byCategory[c.id] || 0 })),
        categoryMappings: state.categoryMappings || {},
        breakingPinId: state.breakingPinId || null,
        aiSummary: !!state.aiSummary,
        aiBindingPresent: !!(env && env.AI),
        appUpdate: publicAppUpdate(state),
        ...ingestionTimes(state),
        seedGeneratedAt: state.seedGeneratedAt || null,
        pushQueue: state.pushQueue || [],
        // proof-এর মতো অভ্যন্তরীণ নোট বাদ; url admin-এর দরকার
        sources: state.sources.map((src) => ({
          ...sourceView(state, src, counts), url: src.url || null,
        })),
        // summary regenerate UI-র জন্য cluster তালিকা
        clusters: [...state.clusters]
          .sort((a, b) => String(b.latestAt).localeCompare(String(a.latestAt)))
          .slice(0, 30)
          .map((c) => ({
            id: c.id, title: c.title, sourceCount: c.sourceCount || c.storyIds.length,
            storyCount: c.storyIds.length, firstAt: c.firstAt, latestAt: c.latestAt,
          })),
        recentStories: [...state.stories].sort(compareStoriesDesc).slice(0, 30)
          .map((s) => ({
            id: s.id, title: s.title, sourceId: s.sourceId, sourceName: s.sourceName,
            publishedAt: s.publishedAt, category: s.category, district: s.district || null,
            own: !!s.own, takenDown: !!s.takenDown,
          })),
      });
    }

    if (method !== "POST" && method !== "DELETE")
      return adminJson({ error: "method-not-allowed" }, 405);
    let body = {};
    // DELETE-এ body থাকতেও পারে, নাও পারে (raw query param-এও দেওয়া যায়)
    const rawBody = await request.text();
    if (rawBody.length > 65_536)
      return adminJson({ error: "body-too-large" }, 413);
    if (rawBody.trim()) {
      try { body = JSON.parse(rawBody); }
      catch { return adminJson({ error: "bad-json" }, 400); }
      if (!body || typeof body !== "object" || Array.isArray(body))
        return adminJson({ error: "bad-body" }, 400);
    } else if (method === "POST") {
      return adminJson({ error: "bad-json" }, 400);
    }

    const bump = async (change) => {
      state.configVersion += 1;
      await store.persist(state, change);
      return adminJson({ ok: true, configVersion: state.configVersion, ...change.extra });
    };

    const srcMatch = path.match(/^\/api\/admin\/sources\/([\w-]+)$/);
    if (srcMatch) {
      const src = state.sources.find((s) => s.id === srcMatch[1]);
      if (!src) return adminJson({ error: "source-not-found" }, 404);
      // enabled স্পষ্ট boolean না হলে বদল নয় — খালি body-তে source
      // নীরবে বন্ধ হয়ে যেত
      if (typeof body.enabled !== "boolean")
        return adminJson({ error: "enabled-boolean-required" }, 400);
      if (body.enabled && !src.url) return adminJson({ error: "source-url-todo-cannot-enable" }, 400);
      src.enabled = !!body.enabled;
      return bump({ type: "source", sourceId: src.id, enabled: src.enabled, extra: { source: { id: src.id, enabled: src.enabled } } });
    }

    if (path === "/api/admin/breaking") {
      if (body.storyId != null && typeof body.storyId !== "string")
        return adminJson({ error: "bad-story-id" }, 400);
      // Pin মোছা (audit #৩৪): DELETE, অথবা আগের মতো POST {storyId: null}
      if (method === "DELETE" || !body.storyId) {
        if (!state.breakingPinId)
          return adminJson({ ok: true, configVersion: state.configVersion, breakingPinId: null });
        state.breakingPinId = null;
        return bump({ type: "breaking", storyId: null, extra: { breakingPinId: null } });
      }
      if (!state.stories.some((s) => s.id === body.storyId))
        return adminJson({ error: "story-not-found" }, 404);
      state.breakingPinId = body.storyId;
      return bump({ type: "breaking", storyId: state.breakingPinId, extra: { breakingPinId: state.breakingPinId } });
    }

    if (path === "/api/admin/takedown") {
      const s = state.stories.find((x) => x.id === body.storyId);
      if (!s) return adminJson({ error: "story-not-found" }, 404);
      if (typeof body.takenDown !== "boolean")
        return adminJson({ error: "taken-down-boolean-required" }, 400);
      s.takenDown = body.takenDown;
      return bump({ type: "takedown", storyId: s.id, takenDown: s.takenDown, extra: { storyId: s.id, takenDown: s.takenDown } });
    }

    if (path === "/api/admin/category-mapping" ||
        path === "/api/admin/category-mapping/delete") {
      const raw = String(body.raw || url.searchParams.get("raw") || "").trim();
      // Mapping মোছা (audit #৩৪): DELETE {raw} / ?raw=…, বা POST …/delete
      if (method === "DELETE" || path.endsWith("/delete")) {
        if (!raw || !(state.categoryMappings || {})[raw])
          return adminJson({ error: "mapping-not-found" }, 404);
        const nextMappings = { ...state.categoryMappings };
        delete nextMappings[raw];
        state.categoryMappings = nextMappings;
        const changedStoryIds = [];
        for (const s of state.stories) {
          const next = mapCategory((s.rawCategory || "").split(" | "), s.url, s.title, state.categoryMappings, s.sourceId);
          if (next !== s.category) { s.category = next; changedStoryIds.push(s.id); }
        }
        return bump({ type: "category-mapping-delete", raw, changedStoryIds,
          extra: { categoryMappings: state.categoryMappings, storiesRecategorized: changedStoryIds.length } });
      }
      if (!raw || raw.length > 200 || !CATEGORY_IDS.has(body.category))
        return adminJson({ error: "bad-mapping" }, 400);
      state.categoryMappings = { ...(state.categoryMappings || {}), [raw]: body.category };
      const changedStoryIds = [];
      for (const s of state.stories) {
        const next = mapCategory((s.rawCategory || "").split(" | "), s.url, s.title, state.categoryMappings, s.sourceId);
        if (next !== s.category) { s.category = next; changedStoryIds.push(s.id); }
      }
      return bump({ type: "category-mapping", raw, category: body.category, changedStoryIds,
        extra: { categoryMappings: state.categoryMappings, storiesRecategorized: changedStoryIds.length } });
    }

    // Workers AI সামারি toggle (default off)। ON হলেও deploy + AI binding
    // ছাড়া AI চলবে না; quota/ব্যর্থতায় extractive fallback (summary.js)।
    if (path === "/api/admin/ai-summary") {
      if (typeof body.enabled !== "boolean")
        return adminJson({ error: "enabled-boolean-required" }, 400);
      state.aiSummary = body.enabled;
      return bump({ type: "ai-summary-toggle", enabled: state.aiSummary,
        extra: { aiSummary: state.aiSummary, aiBindingPresent: !!(env && env.AI) } });
    }

    // সামারি আবার তৈরি: {storyId} | {clusterId} | {all:true}
    // all-এ AI call সর্বোচ্চ AI_MAX_CALLS_PER_RUN, বাকি extractive।
    if (path === "/api/admin/summary/regenerate") {
      const allById = new Map(state.stories.map((s) => [s.id, s]));
      const aiDay = aiCallDayKey().slice(9);
      const aiUsedToday = state.aiCalls && state.aiCalls.day === aiDay ? state.aiCalls.count : 0;
      let aiBudget = state.aiSummary && env.AI
        ? Math.min(AI_MAX_CALLS_PER_RUN, Math.max(0, AI_MAX_CALLS_PER_DAY - aiUsedToday)) : 0;
      const aiBudgetStart = aiBudget;
      const aiCallsChange = () => aiBudgetStart - aiBudget > 0
        ? { day: aiDay, count: aiUsedToday + (aiBudgetStart - aiBudget) } : null;
      const regenStory = async (s) => {
        if (aiBudget > 0 && !(s.autoSummary && s.autoSummary.limited)) {
          aiBudget--;
          const { summary, aiUsed } = await summarizeStorySmart(env, true, s);
          if (aiUsed) { s.autoSummary = summary; s.summaryHash = storySummaryHash(s); return "workers-ai"; }
        }
        const { summary } = await summarizeStorySmart(env, false, s);
        s.autoSummary = summary;
        s.summaryHash = storySummaryHash(s);
        return "extractive";
      };
      if (body.storyId) {
        const s = allById.get(body.storyId);
        if (!s) return adminJson({ error: "story-not-found" }, 404);
        const method = await regenStory(s);
        return bump({ type: "summary-regenerate", storyIds: [s.id], clusterIds: [], aiCalls: aiCallsChange(),
          extra: { storyId: s.id, method, autoSummary: s.autoSummary } });
      }
      if (body.clusterId) {
        const c = state.clusters.find((x) => x.id === body.clusterId);
        if (!c) return adminJson({ error: "cluster-not-found" }, 404);
        for (const id of c.storyIds) ensureStorySummary(allById.get(id));
        c.autoSummary = summarizeCluster(c, allById);
        return bump({ type: "summary-regenerate", storyIds: [], clusterIds: [c.id],
          extra: { clusterId: c.id, method: c.autoSummary.method, autoSummary: c.autoSummary } });
      }
      if (body.all) {
        // এক request-এ সব খবর (৮০০ পর্যন্ত) regenerate Worker CPU
        // সীমায় আটকাতে পারে — সাম্প্রতিক ৩০০টি; বাকিগুলো পরের
        // ingestion-এ hash বদলে এমনিতেই নতুন হয়। সংখ্যা সৎভাবে জানানো হয়।
        const targets = [...state.stories].sort(compareStoriesDesc).slice(0, 300);
        const methods = { extractive: 0, "workers-ai": 0 };
        for (const s of targets) methods[await regenStory(s)]++;
        for (const c of state.clusters) c.autoSummary = summarizeCluster(c, allById);
        return bump({ type: "summary-regenerate", aiCalls: aiCallsChange(),
          storyIds: targets.map((s) => s.id),
          clusterIds: state.clusters.map((c) => c.id),
          extra: { stories: targets.length, totalStories: state.stories.length,
            clusters: state.clusters.length, methods } });
      }
      return adminJson({ error: "storyId-clusterId-or-all-required" }, 400);
    }

    // App update manifest প্রকাশ/বদল (partial — দেওয়া field-ই বদলায়):
    // {versionCode, versionName, apkUrl(https|null), notes, mandatory}
    // bump() দিয়ে configVersion বাড়ে ও D1 meta 'app_update'-এ সংরক্ষিত হয়।
    // update বন্ধ করতে: {apkUrl: null, mandatory: false} একসঙ্গে পাঠাতে হবে।
    if (path === "/api/admin/app-update") {
      const r = normalizeAppUpdate(body, publicAppUpdate(state));
      if (!r.ok) return adminJson({ error: r.error }, 400);
      state.appUpdate = r.value;
      return bump({ type: "app-update", appUpdate: state.appUpdate,
        extra: { appUpdate: state.appUpdate } });
    }

    if (path === "/api/admin/push") {
      const title = String(body.title || "").trim();
      if (!title) return adminJson({ error: "title-required" }, 400);
      if (title.length > 200 || String(body.body || "").length > 1000)
        return adminJson({ error: "push-too-long" }, 400);
      // FCM পরে (Firebase Spark); এখন queue/log — পাঠানো হয়েছে বলে দাবি নয়।
      const push = {
        id: "p_" + Date.now().toString(36),
        title, body: String(body.body || ""), target: String(body.target || "all"),
        storyId: body.storyId || null, status: "queued_fcm_pending",
        createdAt: toDhakaISO(new Date().toISOString()),
      };
      // queue সীমিত: শেষ ১০০টি (FCM এলে পুরোনো log অনন্ত জমবে না)
      state.pushQueue = [...(state.pushQueue || []), push].slice(-100);
      return bump({ type: "push", push, extra: { push } });
    }

    return adminJson({ error: "admin-route-not-found" }, 404);
  }

  if (method === "GET" && path === "/") {
    return jsonWithEtag(request, { name: "KhoborPata API", apiVersion: "1.4.0", configVersion: state.configVersion,
      routes: ["/api/config", "/api/app-update", "/api/home", "/api/latest", "/api/categories/:id", "/api/story/:id",
        "/api/cluster/:id", "/api/sources", "/api/search?q=", "/admin"] });
  }
  return json({ error: "not-found", path }, 404);
}
