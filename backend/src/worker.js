// Cloudflare Worker entry — deploy করা হয়নি; শুধু code। নির্দেশ README-তে।
// Bindings: DB (D1), CONFIG_KV (KV, config cache-এর জায়গা), secret ADMIN_TOKEN।
import { SOURCES } from "./config.js";
import { handleRequest } from "./app.js";
import { currentShard, ingestSources, shardSources } from "./ingest.js";
import { buildClusters } from "./normalize.js";
import { AI_MAX_CALLS_PER_RUN, summarizeStorySmart } from "./summary.js";
import { d1Store, loadStateFromD1, saveIngestionToD1 } from "./store.js";

export default {
  async fetch(request, env) {
    if (!env.DB)
      return new Response(JSON.stringify({ error: "d1-binding-missing", hint: "wrangler.toml-এ DB binding বসিয়ে schema.sql চালান (README)" }),
        { status: 503, headers: { "content-type": "application/json" } });
    const state = await loadStateFromD1(env.DB);
    return handleRequest(request, state, env, d1Store(env.DB));
  },

  // Cron প্রতি ১৫ মিনিট: এক invocation-এ সব source নয়, ৩ shard-এর এক ভাগ (~৪-৫ source)।
  // কারণ: Workers free plan-এর CPU সীমা খুব কম (ঐতিহাসিকভাবে ~10ms) — বড় XML parse
  // সেখানে আটকাতে পারে; README-র সতর্কতা পড়ুন।
  async scheduled(event, env, ctx) {
    if (!env.DB) return;
    ctx.waitUntil((async () => {
      const state = await loadStateFromD1(env.DB);
      const enabled = SOURCES
        .map((s) => ({ ...s, enabled: state.sources.find((x) => x.id === s.id)?.enabled ?? s.enabled }))
        .filter((s) => s.enabled && s.url);
      const shard = shardSources(enabled, currentShard(new Date(event.scheduledTime || Date.now())));
      const { stories, health } = await ingestSources(shard, { overrides: state.categoryMappings });
      // Summary cache: hash মিললে (খবর বদলায়নি) D1-র আগের autoSummary-ই থাকে;
      // বদলালে ingestion-এর নতুন extractive বসে। Toggle ON + AI binding থাকলে
      // বদলানো/নতুন খবরে সীমিত সংখ্যায় AI চেষ্টা, ব্যর্থ হলে extractive-ই থাকে।
      const existing = new Map(state.stories.map((s) => [s.id, s]));
      let aiBudget = state.aiSummary && env.AI ? AI_MAX_CALLS_PER_RUN : 0;
      for (const s of stories) {
        const prev = existing.get(s.id);
        if (prev && prev.autoSummary && prev.summaryHash && prev.summaryHash === s.summaryHash) {
          s.autoSummary = prev.autoSummary;
          continue;
        }
        if (aiBudget > 0 && s.autoSummary && !s.autoSummary.limited) {
          aiBudget--;
          const { summary, aiUsed } = await summarizeStorySmart(env, true, s);
          if (aiUsed) s.autoSummary = summary;
        }
      }
      // cluster সাম্প্রতিক সব খবর নিয়ে (নতুন + D1-তে থাকা)
      const recent = [...stories, ...state.stories].filter(
        (s) => s.publishedAt && Date.now() - Date.parse(s.publishedAt) < 48 * 3600_000
      );
      const seen = new Set(), merged = [];
      for (const s of recent) if (!seen.has(s.id)) { seen.add(s.id); merged.push(s); }
      const clusters = buildClusters(merged.slice(0, 300));
      await saveIngestionToD1(env.DB, stories, health, clusters);
    })());
  },
};
