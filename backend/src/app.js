// API + Admin router — Worker ও local Node dev server দুটোতেই একই logic।
// state: {configVersion, sources[], stories[], clusters[], breakingPinId,
//         categoryMappings{}, pushQueue[], health{sourceId:health},
//         appUpdate{versionCode,versionName,apkUrl,notes,mandatory}}
// store.persist(state, change) দিয়ে admin বদল সংরক্ষিত হয় (D1 বা memory)।
import { CATEGORIES, CATEGORY_IDS, DEFAULT_APP_UPDATE, DISTRICTS, normalizeAppUpdate } from "./config.js";
import { clusterComparison, mapCategory, toDhakaISO } from "./normalize.js";
import {
  AI_MAX_CALLS_PER_RUN, ensureClusterSummary, ensureStorySummary,
  storySummaryHash, summarizeCluster, summarizeStorySmart,
} from "./summary.js";
import { ADMIN_HTML } from "./admin-page.js";
import { normalizeDistrictName } from "./districts.js";

const json = (data, status = 200, extra = {}) =>
  new Response(JSON.stringify(data), {
    status,
    headers: { "content-type": "application/json; charset=utf-8", "access-control-allow-origin": "*", ...extra },
  });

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
  const method = request.method.toUpperCase();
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

export function publicStory(s, { full = false } = {}) {
  return {
    id: s.id, sourceId: s.sourceId, sourceName: s.sourceName, title: s.title,
    summary: s.summary || "", imageUrl: s.imageUrl || null, url: s.url,
    publishedAt: s.publishedAt, category: s.category, district: s.district || null,
    own: !!s.own,
    // autoSummary: {text, bullets[], limited, method} — পুরোনো state-এ না থাকলে এখানেই তৈরি
    autoSummary: ensureStorySummary(s),
    // বাইরের খবরে bodyText সবসময় null; নিজের লেখা শুধু story detail-এ পুরো
    bodyText: s.own && full ? s.bodyText || null : null,
  };
}

// Home feed-এর হালকা story: ধীর নেটে (2.5KB/s) পুরো summary/autoSummary
// পাঠালে timeout হয়। কার্ডের জন্য যতটুকু লাগে ততটুকুই; পুরো লেখা
// /api/story/:id-তে। bodyText home-এ কখনো নয়।
export function slimStory(s) {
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
  const a = ensureStorySummary(s);
  return {
    id: s.id, sourceId: s.sourceId, sourceName: s.sourceName, title: s.title,
    summary: cut(s.summary, 180), imageUrl: s.imageUrl || null, url: s.url,
    publishedAt: s.publishedAt, category: s.category, district: s.district || null,
    own: !!s.own,
    autoSummary: a ? {
      text: cut(a.text, 360),
      bullets: (a.bullets || []).slice(0, 3).map((b) => cut(b, 180)),
      limited: !!a.limited, method: a.method || "extractive",
    } : null,
    bodyText: null,
  };
}

function visibleStories(state) {
  const enabled = new Set(state.sources.filter((s) => s.enabled).map((s) => s.id));
  return state.stories
    .filter((s) => enabled.has(s.sourceId) && !s.takenDown)
    .sort((a, b) => String(b.publishedAt).localeCompare(String(a.publishedAt)));
}

function visibleClusters(state, stories) {
  const ids = new Set(stories.map((s) => s.id));
  return state.clusters
    .map((c) => {
      const storyIds = c.storyIds.filter((id) => ids.has(id));
      // সদস্য বাদ গেলে (takedown/source off) cache সামারি বাতিল — আবার তৈরি হবে
      return { ...c, storyIds, autoSummary: storyIds.length === c.storyIds.length ? c.autoSummary : null };
    })
    .filter((c) => c.storyIds.length >= 2);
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
  const url = new URL(request.url);
  const path = url.pathname.replace(/\/$/, "") || "/";
  const method = request.method.toUpperCase();
  if (method === "OPTIONS") return new Response(null, { headers: { "access-control-allow-origin": "*", "access-control-allow-headers": "authorization,content-type", "access-control-allow-methods": "GET,POST,DELETE,OPTIONS" } });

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
      visibleCache = {
        stories,
        byId: new Map(stories.map((x) => [x.id, x])),
        clusters: visibleClusters(state, stories),
      };
    }
    return visibleCache;
  };
  const limit = Math.min(100, Math.max(1, parseInt(url.searchParams.get("limit") || "30", 10) || 30));

  // ---------- Public API ----------
  if (method === "GET" && path === "/api/config") {
    return jsonWithEtag(request, {
      configVersion: state.configVersion,
      generatedAt: toDhakaISO(new Date().toISOString()),
      categories: CATEGORIES,
      districts: DISTRICTS,
      sources: state.sources.map((s) => ({ id: s.id, name: s.name, type: s.type, own: !!s.own, enabled: !!s.enabled })),
      breakingPinId: state.breakingPinId || null,
      categoryMappings: state.categoryMappings || {},
      aiSummary: !!state.aiSummary, // Workers AI সামারি toggle (default off)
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
    const counts = {};
    for (const s of stories) counts[s.category] = (counts[s.category] || 0) + 1;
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
      sources: state.sources.map((s) => ({ id: s.id, name: s.name, type: s.type, own: !!s.own, enabled: !!s.enabled })),
      breakingId: breaking ? breaking.id : null,
      stories: [...union.values()]
        .sort((a, b) => String(b.publishedAt).localeCompare(String(a.publishedAt)))
        .map((s) => slimStory(s)),
      clusters: homeClusters.map((c) => ({
        id: c.id, title: c.title, storyIds: c.storyIds, firstAt: c.firstAt, latestAt: c.latestAt,
        sourceCount: new Set(c.storyIds.map((id) => byId.get(id)?.sourceId)).size,
        sources: [...new Set(c.storyIds.map((id) => byId.get(id)?.sourceName).filter(Boolean))],
        autoSummary: ensureClusterSummary(c, byId),
      })),
      categories: CATEGORIES.map((c) => ({ ...c, count: counts[c.id] || 0 })),
    });
  }

  // সর্বশেষ খবর; filter: source, district (একরূপ বানান — "রাঙামাটি"
  // পাঠালেও "রাঙ্গামাটি" মিলবে), category। limit সর্বোচ্চ ১০০।
  if (method === "GET" && path === "/api/latest") {
    const source = url.searchParams.get("source");
    const districtRaw = url.searchParams.get("district");
    const district = districtRaw ? normalizeDistrictName(districtRaw) : null;
    const category = url.searchParams.get("category");
    if (category && !CATEGORY_IDS.has(category))
      return json({ error: "unknown-category" }, 404);
    let list = visible().stories;
    if (source) list = list.filter((s) => s.sourceId === source);
    if (district) list = list.filter((s) => s.district === district);
    if (category) list = list.filter((s) => s.category === category);
    return jsonWithEtag(request, {
      configVersion: state.configVersion,
      total: list.length,
      filters: { source: source || null, district, category: category || null },
      stories: list.slice(0, limit).map((s) => publicStory(s)),
    });
  }

  const catMatch = path.match(/^\/api\/categories\/([\w-]+)$/);
  if (method === "GET" && catMatch) {
    if (!CATEGORY_IDS.has(catMatch[1])) return json({ error: "unknown-category" }, 404);
    const list = visible().stories.filter((s) => s.category === catMatch[1]);
    return jsonWithEtag(request, { category: CATEGORIES.find((c) => c.id === catMatch[1]), total: list.length, stories: list.slice(0, limit).map((s) => publicStory(s)) });
  }

  const storyMatch = path.match(/^\/api\/story\/([\w-]+)$/);
  if (method === "GET" && storyMatch) {
    const { byId, clusters } = visible();
    const s = byId.get(storyMatch[1]);
    if (!s) return json({ error: "story-not-found" }, 404);
    const cluster = clusters.find((c) => c.storyIds.includes(s.id));
    return jsonWithEtag(request, {
      story: publicStory(s, { full: true }),
      clusterId: cluster ? cluster.id : null,
      sameEvent: cluster
        ? cluster.storyIds.filter((id) => id !== s.id).map((id) => publicStory(byId.get(id)))
        : [],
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
    return jsonWithEtag(request, {
      sources: state.sources.map((s) => ({
        id: s.id, name: s.name, type: s.type, own: !!s.own, enabled: !!s.enabled,
        health: (state.health || {})[s.id] || null,
      })),
    });
  }

  if (method === "GET" && path === "/api/search") {
    const q = (url.searchParams.get("q") || "").trim();
    if (!q) return json({ error: "q-required" }, 400);
    const list = visible().stories.filter((s) => s.title.includes(q) || (s.summary || "").includes(q));
    return jsonWithEtag(request, { q, total: list.length, stories: list.slice(0, limit).map((s) => publicStory(s)) });
  }

  // ---------- Admin ---------- (/admin পাতা ওপরে হালকা route-এ)
  if (path.startsWith("/api/admin/")) {
    if (!env.ADMIN_TOKEN) return json({ error: "admin-token-not-configured" }, 503);
    const auth = request.headers.get("authorization") || "";
    const presented = auth.startsWith("Bearer ") ? auth.slice(7) : "";
    if (!constantTimeEqual(presented, env.ADMIN_TOKEN))
      return json({ error: "unauthorized" }, 401);

    if (method === "GET" && path === "/api/admin/state") {
      return json({
        configVersion: state.configVersion,
        categories: CATEGORIES,
        categoryMappings: state.categoryMappings || {},
        breakingPinId: state.breakingPinId || null,
        aiSummary: !!state.aiSummary,
        appUpdate: publicAppUpdate(state),
        ...ingestionTimes(state),
        pushQueue: state.pushQueue || [],
        sources: state.sources.map((s) => ({ ...s, health: (state.health || {})[s.id] || null })),
        recentStories: [...state.stories]
          .sort((a, b) => String(b.publishedAt).localeCompare(String(a.publishedAt)))
          .slice(0, 30)
          .map((s) => ({ ...publicStory(s), takenDown: !!s.takenDown })),
      });
    }

    if (method !== "POST" && method !== "DELETE")
      return json({ error: "method-not-allowed" }, 405);
    let body = {};
    // DELETE-এ body থাকতেও পারে, নাও পারে (raw query param-এও দেওয়া যায়)
    const rawBody = await request.text();
    if (rawBody.trim()) {
      try { body = JSON.parse(rawBody); }
      catch { return json({ error: "bad-json" }, 400); }
    } else if (method === "POST") {
      return json({ error: "bad-json" }, 400);
    }

    const bump = async (change) => {
      state.configVersion += 1;
      await store.persist(state, change);
      return json({ ok: true, configVersion: state.configVersion, ...change.extra });
    };

    const srcMatch = path.match(/^\/api\/admin\/sources\/([\w-]+)$/);
    if (srcMatch) {
      const src = state.sources.find((s) => s.id === srcMatch[1]);
      if (!src) return json({ error: "source-not-found" }, 404);
      if (body.enabled && !src.url) return json({ error: "source-url-todo-cannot-enable" }, 400);
      src.enabled = !!body.enabled;
      return bump({ type: "source", sourceId: src.id, enabled: src.enabled, extra: { source: { id: src.id, enabled: src.enabled } } });
    }

    if (path === "/api/admin/breaking") {
      // Pin মোছা (audit #৩৪): DELETE, অথবা আগের মতো POST {storyId: null}
      if (method === "DELETE" || !body.storyId) {
        if (!state.breakingPinId)
          return json({ ok: true, configVersion: state.configVersion, breakingPinId: null });
        state.breakingPinId = null;
        return bump({ type: "breaking", storyId: null, extra: { breakingPinId: null } });
      }
      if (!state.stories.some((s) => s.id === body.storyId))
        return json({ error: "story-not-found" }, 404);
      state.breakingPinId = body.storyId;
      return bump({ type: "breaking", storyId: state.breakingPinId, extra: { breakingPinId: state.breakingPinId } });
    }

    if (path === "/api/admin/takedown") {
      const s = state.stories.find((x) => x.id === body.storyId);
      if (!s) return json({ error: "story-not-found" }, 404);
      s.takenDown = body.takenDown !== false;
      return bump({ type: "takedown", storyId: s.id, takenDown: s.takenDown, extra: { storyId: s.id, takenDown: s.takenDown } });
    }

    if (path === "/api/admin/category-mapping" ||
        path === "/api/admin/category-mapping/delete") {
      const raw = String(body.raw || url.searchParams.get("raw") || "").trim();
      // Mapping মোছা (audit #৩৪): DELETE {raw} / ?raw=…, বা POST …/delete
      if (method === "DELETE" || path.endsWith("/delete")) {
        if (!raw || !(state.categoryMappings || {})[raw])
          return json({ error: "mapping-not-found" }, 404);
        const nextMappings = { ...state.categoryMappings };
        delete nextMappings[raw];
        state.categoryMappings = nextMappings;
        let changed = 0;
        for (const s of state.stories) {
          const next = mapCategory((s.rawCategory || "").split(" | "), s.url, s.title, state.categoryMappings, s.sourceId);
          if (next !== s.category) { s.category = next; changed++; }
        }
        return bump({ type: "category-mapping-delete", raw,
          extra: { categoryMappings: state.categoryMappings, storiesRecategorized: changed } });
      }
      if (!raw || !CATEGORY_IDS.has(body.category)) return json({ error: "bad-mapping" }, 400);
      state.categoryMappings = { ...(state.categoryMappings || {}), [raw]: body.category };
      let changed = 0;
      for (const s of state.stories) {
        const next = mapCategory((s.rawCategory || "").split(" | "), s.url, s.title, state.categoryMappings, s.sourceId);
        if (next !== s.category) { s.category = next; changed++; }
      }
      return bump({ type: "category-mapping", raw, category: body.category, extra: { categoryMappings: state.categoryMappings, storiesRecategorized: changed } });
    }

    // Workers AI সামারি toggle (default off)। ON হলেও deploy + AI binding
    // ছাড়া AI চলবে না; quota/ব্যর্থতায় extractive fallback (summary.js)।
    if (path === "/api/admin/ai-summary") {
      state.aiSummary = !!body.enabled;
      return bump({ type: "ai-summary-toggle", enabled: state.aiSummary,
        extra: { aiSummary: state.aiSummary, aiBindingPresent: !!(env && env.AI) } });
    }

    // সামারি আবার তৈরি: {storyId} | {clusterId} | {all:true}
    // all-এ AI call সর্বোচ্চ AI_MAX_CALLS_PER_RUN, বাকি extractive।
    if (path === "/api/admin/summary/regenerate") {
      const allById = new Map(state.stories.map((s) => [s.id, s]));
      let aiBudget = state.aiSummary && env.AI ? AI_MAX_CALLS_PER_RUN : 0;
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
        if (!s) return json({ error: "story-not-found" }, 404);
        const method = await regenStory(s);
        return bump({ type: "summary-regenerate", storyIds: [s.id], clusterIds: [],
          extra: { storyId: s.id, method, autoSummary: s.autoSummary } });
      }
      if (body.clusterId) {
        const c = state.clusters.find((x) => x.id === body.clusterId);
        if (!c) return json({ error: "cluster-not-found" }, 404);
        for (const id of c.storyIds) ensureStorySummary(allById.get(id));
        c.autoSummary = summarizeCluster(c, allById);
        return bump({ type: "summary-regenerate", storyIds: [], clusterIds: [c.id],
          extra: { clusterId: c.id, method: c.autoSummary.method, autoSummary: c.autoSummary } });
      }
      if (body.all) {
        const methods = { extractive: 0, "workers-ai": 0 };
        for (const s of state.stories) methods[await regenStory(s)]++;
        for (const c of state.clusters) c.autoSummary = summarizeCluster(c, allById);
        return bump({ type: "summary-regenerate",
          storyIds: state.stories.map((s) => s.id),
          clusterIds: state.clusters.map((c) => c.id),
          extra: { stories: state.stories.length, clusters: state.clusters.length, methods } });
      }
      return json({ error: "storyId-clusterId-or-all-required" }, 400);
    }

    // App update manifest প্রকাশ/বদল (partial — দেওয়া field-ই বদলায়):
    // {versionCode, versionName, apkUrl(https|null), notes, mandatory}
    // bump() দিয়ে configVersion বাড়ে ও D1 meta 'app_update'-এ সংরক্ষিত হয়।
    // update বন্ধ করতে: {apkUrl: null, mandatory: false} একসঙ্গে পাঠাতে হবে।
    if (path === "/api/admin/app-update") {
      const r = normalizeAppUpdate(body, publicAppUpdate(state));
      if (!r.ok) return json({ error: r.error }, 400);
      state.appUpdate = r.value;
      return bump({ type: "app-update", appUpdate: state.appUpdate,
        extra: { appUpdate: state.appUpdate } });
    }

    if (path === "/api/admin/push") {
      const title = String(body.title || "").trim();
      if (!title) return json({ error: "title-required" }, 400);
      // FCM পরে (Firebase Spark); এখন queue/log — পাঠানো হয়েছে বলে দাবি নয়।
      const push = {
        id: "p_" + Date.now().toString(36),
        title, body: String(body.body || ""), target: String(body.target || "all"),
        storyId: body.storyId || null, status: "queued_fcm_pending",
        createdAt: toDhakaISO(new Date().toISOString()),
      };
      state.pushQueue = [...(state.pushQueue || []), push];
      return bump({ type: "push", push, extra: { push } });
    }

    return json({ error: "admin-route-not-found" }, 404);
  }

  if (method === "GET" && path === "/") {
    return jsonWithEtag(request, { name: "KhoborPata API", configVersion: state.configVersion,
      routes: ["/api/config", "/api/app-update", "/api/home", "/api/latest", "/api/categories/:id", "/api/story/:id",
        "/api/cluster/:id", "/api/sources", "/api/search?q=", "/admin"] });
  }
  return json({ error: "not-found", path }, 404);
}
