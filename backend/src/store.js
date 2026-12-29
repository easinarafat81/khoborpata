// State store: local memory (dev/test) ও Cloudflare D1 (Worker)।
import { DEFAULT_APP_UPDATE, LIMITS, normalizeAppUpdate, SOURCES } from "./config.js";

export function emptyState() {
  return {
    configVersion: 1,
    sources: SOURCES.map((s) => ({ ...s })),
    stories: [],
    clusters: [],
    breakingPinId: null,
    categoryMappings: {},
    aiSummary: false, // Workers AI সামারি toggle — default off
    aiCalls: { day: "", count: 0 }, // দৈনিক AI call গণনা (v1.5.0 quota রক্ষা)
    // App update manifest — default-এ apkUrl null = update নেই (config.js)
    appUpdate: { ...DEFAULT_APP_UPDATE },
    lastIngestionAt: null, // স্পষ্ট মান থাকলে; নইলে health থেকে হিসাব (app.js)
    seedGeneratedAt: null, // seed data হলে তার তৈরির সময় (dev server বসায়)
    pushQueue: [],
    health: {},
  };
}

const parseSummary = (raw) => {
  if (!raw) return null;
  try {
    const s = typeof raw === "string" ? JSON.parse(raw) : raw;
    if (s && typeof s.text === "string" && Array.isArray(s.bullets)) return s;
  } catch { /* ভাঙা cache — API-তে আবার তৈরি হবে */ }
  return null;
};

export function memoryStore(state) {
  return { state, persist: async () => {} };
}

// ---------- D1 ----------
const storyFromRow = (r) => ({
  id: r.id, sourceId: r.source_id, sourceName: r.source_name, title: r.title,
  summary: r.summary || "", imageUrl: r.image_url, url: r.url,
  publishedAt: r.published_at, category: r.category, district: r.district,
  own: !!r.own, bodyText: r.own ? r.body_text : null,
  rawCategory: r.raw_category || "", takenDown: !!r.taken_down,
  autoSummary: parseSummary(r.auto_summary), summaryHash: r.summary_hash || null,
});

export async function loadStateFromD1(db) {
  const state = emptyState();
  const [meta, sourceRows, storyRows, clusterRows, pushRows] = await Promise.all([
    db.prepare("SELECT key, value FROM meta").all(),
    db.prepare("SELECT * FROM sources").all(),
    // সাম্প্রতিক সব source-এর খবর — cluster rebuild-এর জানালা (৪৮ ঘণ্টা)
    // যেন load সীমায় কেটে না যায়, সীমা config-এর clusterMaxStories
    db.prepare(`SELECT * FROM stories ORDER BY published_at DESC LIMIT ${LIMITS.clusterMaxStories}`).all(),
    db.prepare("SELECT * FROM clusters ORDER BY latest_at DESC LIMIT 100").all(),
    db.prepare("SELECT * FROM push_queue ORDER BY created_at DESC LIMIT 50").all(),
  ]);
  for (const row of meta.results || []) {
    if (row.key === "config_version") state.configVersion = parseInt(row.value, 10) || 1;
    if (row.key === "breaking_pin_id") state.breakingPinId = row.value || null;
    if (row.key === "category_mappings") {
      try {
        const parsed = JSON.parse(row.value);
        if (parsed && typeof parsed === "object" && !Array.isArray(parsed))
          state.categoryMappings = parsed;
      } catch { /* ভাঙা মান — খালি mapping-ই থাকে */ }
    }
    if (row.key === "ai_summary") state.aiSummary = row.value === "1";
    if (row.key.startsWith("ai_calls_"))
      state.aiCalls = { day: row.key.slice(9), count: parseInt(row.value, 10) || 0 };
    if (row.key === "app_update") {
      try {
        const r = normalizeAppUpdate(JSON.parse(row.value));
        if (r.ok) state.appUpdate = r.value; // ভাঙা/ভুল মান হলে default-ই থাকে
      } catch { /* ignore — default manifest (apkUrl null) */ }
    }
  }
  const dbSources = new Map((sourceRows.results || []).map((r) => [r.id, r]));
  state.sources = state.sources.map((s) => {
    const r = dbSources.get(s.id);
    if (!r) return s;
    state.health[s.id] = {
      sourceId: s.id, ok: !!r.health_ok, itemCount: r.health_items || 0,
      error: r.health_error, lastAttemptAt: r.last_attempt_at,
      lastSuccessAt: r.last_success_at, latestItemAt: r.latest_item_at,
    };
    return { ...s, enabled: !!r.enabled };
  });
  state.stories = (storyRows.results || []).map(storyFromRow);
  state.clusters = (clusterRows.results || []).map((r) => {
    let storyIds = [];
    try {
      const parsed = JSON.parse(r.story_ids || "[]");
      if (Array.isArray(parsed)) storyIds = parsed.filter((id) => typeof id === "string");
    } catch { /* ভাঙা সারি — cluster খালি ধরা হয়, পুরো API ভাঙে না */ }
    return {
      id: r.id, title: r.title, storyIds,
      firstAt: r.first_at, latestAt: r.latest_at, sourceCount: r.source_count,
      autoSummary: parseSummary(r.auto_summary),
    };
  }).filter((c) => c.storyIds.length >= 2);
  state.pushQueue = (pushRows.results || []).map((r) => ({
    id: r.id, title: r.title, body: r.body, target: r.target,
    storyId: r.story_id, status: r.status, createdAt: r.created_at,
  })).reverse();
  return state;
}

export function d1Store(db) {
  return {
    async persist(state, change) {
      const stmts = [
        db.prepare("INSERT INTO meta(key,value) VALUES('config_version',?) ON CONFLICT(key) DO UPDATE SET value=excluded.value")
          .bind(String(state.configVersion)),
      ];
      if (change.type === "source")
        stmts.push(db.prepare("UPDATE sources SET enabled=? WHERE id=?").bind(change.enabled ? 1 : 0, change.sourceId));
      if (change.type === "breaking")
        stmts.push(db.prepare("INSERT INTO meta(key,value) VALUES('breaking_pin_id',?) ON CONFLICT(key) DO UPDATE SET value=excluded.value")
          .bind(change.storyId || ""));
      if (change.type === "takedown")
        stmts.push(db.prepare("UPDATE stories SET taken_down=? WHERE id=?").bind(change.takenDown ? 1 : 0, change.storyId));
      if (change.type === "category-mapping" || change.type === "category-mapping-delete") {
        stmts.push(db.prepare("INSERT INTO meta(key,value) VALUES('category_mappings',?) ON CONFLICT(key) DO UPDATE SET value=excluded.value")
          .bind(JSON.stringify(state.categoryMappings)));
        // শুধু যেসব খবরের বিভাগ সত্যিই বদলেছে (আগে সব ৮০০ খবরে UPDATE)
        const changedIds = change.changedStoryIds ||
          state.stories.map((s) => s.id);
        for (const id of changedIds) {
          const s = state.stories.find((x) => x.id === id);
          if (s) stmts.push(db.prepare("UPDATE stories SET category=? WHERE id=?").bind(s.category, s.id));
        }
      }
      if (change.type === "ai-summary-toggle")
        stmts.push(db.prepare("INSERT INTO meta(key,value) VALUES('ai_summary',?) ON CONFLICT(key) DO UPDATE SET value=excluded.value")
          .bind(change.enabled ? "1" : "0"));
      if (change.aiCalls)
        stmts.push(db.prepare("INSERT INTO meta(key,value) VALUES(?,?) ON CONFLICT(key) DO UPDATE SET value=excluded.value")
          .bind(`ai_calls_${change.aiCalls.day}`, String(change.aiCalls.count)));
      if (change.type === "summary-regenerate") {
        for (const id of change.storyIds || []) {
          const s = state.stories.find((x) => x.id === id);
          if (s) stmts.push(db.prepare("UPDATE stories SET auto_summary=?, summary_hash=? WHERE id=?")
            .bind(s.autoSummary ? JSON.stringify(s.autoSummary) : null, s.summaryHash || null, id));
        }
        for (const id of change.clusterIds || []) {
          const c = state.clusters.find((x) => x.id === id);
          if (c) stmts.push(db.prepare("UPDATE clusters SET auto_summary=? WHERE id=?")
            .bind(c.autoSummary ? JSON.stringify(c.autoSummary) : null, id));
        }
      }
      if (change.type === "app-update")
        stmts.push(db.prepare("INSERT INTO meta(key,value) VALUES('app_update',?) ON CONFLICT(key) DO UPDATE SET value=excluded.value")
          .bind(JSON.stringify(state.appUpdate)));
      if (change.type === "push") {
        const p = change.push;
        stmts.push(db.prepare("INSERT INTO push_queue(id,title,body,target,story_id,status,created_at) VALUES(?,?,?,?,?,?,?)")
          .bind(p.id, p.title, p.body, p.target, p.storyId, p.status, p.createdAt));
      }
      // D1 batch সীমা এড়াতে খণ্ডে খণ্ডে (summary-all-এ শত শত UPDATE);
      // খণ্ডের মাঝে ব্যর্থ হলে আংশিক প্রয়োগ হতে পারে — config_version
      // প্রথম খণ্ডেই থাকে বলে অ্যাপ sync-এ নতুন অবস্থা টেনে নেবে
      for (let i = 0; i < stmts.length; i += 50)
        await db.batch(stmts.slice(i, i + 50));
    },
  };
}

export async function saveIngestionToD1(db, stories, healthList, clusters, aiCalls = null) {
  const stmts = [];
  if (aiCalls)
    stmts.push(db.prepare("INSERT INTO meta(key,value) VALUES(?,?) ON CONFLICT(key) DO UPDATE SET value=excluded.value")
      .bind(`ai_calls_${aiCalls.day}`, String(aiCalls.count)));
  for (const s of stories) {
    // auto_summary cache: খবর update হলে ingestion-এ নতুন সামারি তৈরি হয়ে এখানে বসে;
    // hash মিললে worker আগের cache-ই রেখে দেয় (worker.js), তাই অযথা বদল হয় না।
    stmts.push(db.prepare(
      `INSERT INTO stories(id,source_id,source_name,title,summary,image_url,url,published_at,category,district,own,body_text,raw_category,auto_summary,summary_hash)
       VALUES(?,?,?,?,?,?,?,?,?,?,?,?,?,?,?)
       ON CONFLICT(id) DO UPDATE SET title=excluded.title, summary=excluded.summary,
         image_url=excluded.image_url, published_at=excluded.published_at, category=excluded.category,
         district=excluded.district, body_text=excluded.body_text,
         source_name=excluded.source_name, raw_category=excluded.raw_category,
         auto_summary=excluded.auto_summary, summary_hash=excluded.summary_hash`
    ).bind(s.id, s.sourceId, s.sourceName, s.title, s.summary, s.imageUrl, s.url,
      s.publishedAt, s.category, s.district, s.own ? 1 : 0, s.own ? s.bodyText : null, s.rawCategory || "",
      s.autoSummary ? JSON.stringify(s.autoSummary) : null, s.summaryHash || null));
  }
  for (const h of healthList) {
    stmts.push(db.prepare(
      `INSERT INTO sources(id,enabled,health_ok,health_items,health_error,last_attempt_at,last_success_at,latest_item_at)
       VALUES(?,1,?,?,?,?,?,?)
       ON CONFLICT(id) DO UPDATE SET health_ok=excluded.health_ok, health_items=excluded.health_items,
         health_error=excluded.health_error, last_attempt_at=excluded.last_attempt_at,
         last_success_at=COALESCE(excluded.last_success_at, sources.last_success_at),
         latest_item_at=excluded.latest_item_at`
    ).bind(h.sourceId, h.ok ? 1 : 0, h.itemCount, h.error, h.lastAttemptAt, h.lastSuccessAt, h.latestItemAt));
  }
  if (clusters) {
    stmts.push(db.prepare("DELETE FROM clusters"));
    for (const c of clusters)
      stmts.push(db.prepare("INSERT INTO clusters(id,title,story_ids,first_at,latest_at,source_count,auto_summary) VALUES(?,?,?,?,?,?,?)")
        .bind(c.id, c.title, JSON.stringify(c.storyIds), c.firstAt, c.latestAt, c.sourceCount || c.storyIds.length,
          c.autoSummary ? JSON.stringify(c.autoSummary) : null));
  }
  // পুরোনো বাইরের খবর পরিষ্কার (নিজের লেখা থাকে)। datetime(published_at)
  // offsetসহ ISO-কে UTC-তে বদলে তুলনা করে — আগে string তুলনায়
  // "2026-12-29T…+06:00" বনাম "2026-12-22 08:00:00" সীমানায় ভুল হতো
  // (audit #৪২)। তারিখহীন বাইরের খবরও মোছে (ingestion-এ এখন ঢোকেই না)।
  stmts.push(db.prepare(
    "DELETE FROM stories WHERE own=0 AND (published_at IS NULL OR datetime(published_at) < datetime('now','-7 days'))"));
  // push queue শেষ ১০০টি
  stmts.push(db.prepare(
    "DELETE FROM push_queue WHERE id NOT IN (SELECT id FROM push_queue ORDER BY created_at DESC LIMIT 100)"));
  for (let i = 0; i < stmts.length; i += 50)
    await db.batch(stmts.slice(i, i + 50));
}
