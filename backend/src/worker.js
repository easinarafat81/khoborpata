// Cloudflare Worker entry — live deploy (নতুন deploy README অনুযায়ী, অনুমতিতে)।
// Bindings: DB (D1), AI (Workers AI, ঐচ্ছিক), secret ADMIN_TOKEN।
import { LIMITS, SOURCES } from "./config.js";
import { handleRequest, isLightRequest } from "./app.js";
import { currentShard, ingestSources, shardSources } from "./ingest.js";
import { buildClusters } from "./normalize.js";
import { AI_MAX_CALLS_PER_DAY, AI_MAX_CALLS_PER_RUN, aiCallDayKey, summarizeStorySmart } from "./summary.js";
import { d1Store, loadStateFromD1, saveIngestionToD1 } from "./store.js";

export default {
  async fetch(request, env) {
    // /admin পাতা ও 404-এর মতো হালকা route-এ D1 থেকে পুরো state
    // টানা হয় না (audit #২৯)
    if (isLightRequest(request))
      return handleRequest(request, null, env);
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
      // দৈনিক সীমা: per-run ৫ হলেও দিনে AI_MAX_CALLS_PER_DAY-এর বেশি নয়
      const aiDay = aiCallDayKey().slice(9);
      const aiUsedToday = state.aiCalls && state.aiCalls.day === aiDay ? state.aiCalls.count : 0;
      let aiBudget = state.aiSummary && env.AI
        ? Math.min(AI_MAX_CALLS_PER_RUN, Math.max(0, AI_MAX_CALLS_PER_DAY - aiUsedToday)) : 0;
      const aiBudgetStart = aiBudget;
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
      // Cluster প্রতিবার সব source-এর সাম্প্রতিক (৪৮ ঘণ্টা) খবর নিয়ে
      // rebuild হয় — shard-এর খবর দিয়ে নয়। আগের slice(0, 300) আর
      // shard-আগে ক্রমে বর্তমান shard-এর বাইরের পত্রিকার খবর কেটে
      // যেত, আর saveIngestion পুরো clusters টেবিল মুছে নতুনটা বসায়
      // বলে cluster ২ পত্রিকায় নেমে আসত/হারিয়ে যেত। এখন: নতুন +
      // D1-র সব খবর, id দিয়ে dedupe (নতুনটাই থাকে), সময় অনুযায়ী
      // সাজিয়ে সর্বোচ্চ clusterMaxStories — কোনো source-সীমা নেই।
      const cutoff = Date.now() - LIMITS.clusterWindowHours * 3600_000;
      const enabledIds = new Set(enabled.map((x) => x.id));
      const seen = new Set(), merged = [];
      for (const s of [...stories, ...state.stories]) {
        if (!s.publishedAt || Date.parse(s.publishedAt) < cutoff) continue;
        // takedown/বন্ধ source-এর খবর cluster-এ নয় — নইলে তার headline
        // cluster শিরোনাম/সামারিতে থেকে যেত
        if (s.takenDown || !enabledIds.has(s.sourceId)) continue;
        if (seen.has(s.id)) continue;
        seen.add(s.id); merged.push(s);
      }
      merged.sort((a, b) => String(b.publishedAt).localeCompare(String(a.publishedAt)));
      const clusters = buildClusters(merged.slice(0, LIMITS.clusterMaxStories));
      const aiCallsMade = aiBudgetStart - aiBudget;
      await saveIngestionToD1(env.DB, stories, health, clusters,
        aiCallsMade > 0 ? { day: aiDay, count: aiUsedToday + aiCallsMade } : null);
    })());
  },
};
