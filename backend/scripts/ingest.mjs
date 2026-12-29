// আসল feed/sitemap থেকে ingestion করে seed.json লেখে (বানানো খবর নয়)।
// চালানো: node scripts/ingest.mjs
import { writeFile } from "node:fs/promises";
import { fileURLToPath } from "node:url";
import { dirname, join } from "node:path";
import { SOURCES } from "../src/config.js";
import { ingestSources } from "../src/ingest.js";
import { buildClusters, toDhakaISO } from "../src/normalize.js";

const here = dirname(fileURLToPath(import.meta.url));
const enabled = SOURCES.filter((s) => s.enabled && s.url);
console.log(`Ingestion: ${enabled.length} enabled source…`);
const { stories, health } = await ingestSources(enabled);
for (const h of health)
  console.log(`  ${h.sourceId}: ${h.ok ? `${h.itemCount} খবর (সর্বশেষ ${h.latestItemAt || "?"})` : "ব্যর্থ — " + h.error}`);
for (const s of SOURCES.filter((x) => !x.enabled))
  console.log(`  ${s.id}: বন্ধ (${s.url ? "fetch যাচাই বাকি" : "URL TODO"})`);

const clusters = buildClusters(stories);
const seed = {
  generatedAt: toDhakaISO(new Date().toISOString()),
  configVersion: 1,
  sources: SOURCES.map((s) => ({ id: s.id, name: s.name, type: s.type, own: !!s.own, enabled: !!s.enabled })),
  health,
  stories: stories.map((s) => ({
    id: s.id, sourceId: s.sourceId, sourceName: s.sourceName, title: s.title,
    summary: s.summary || "", imageUrl: s.imageUrl || null, url: s.url,
    publishedAt: s.publishedAt, category: s.category, district: s.district || null,
    own: !!s.own, bodyText: s.own ? s.bodyText : null,
    rawCategory: s.rawCategory || "", takenDown: false,
    autoSummary: s.autoSummary, summaryHash: s.summaryHash || null,
  })),
  clusters: clusters.map((c) => ({
    id: c.id, title: c.title, storyIds: c.storyIds, firstAt: c.firstAt, latestAt: c.latestAt,
    sourceCount: c.sourceCount, autoSummary: c.autoSummary,
  })),
};
await writeFile(join(here, "..", "seed.json"), JSON.stringify(seed, null, 1) + "\n");
console.log(`seed.json লেখা হয়েছে: ${seed.stories.length} খবর, ${seed.clusters.length} cluster`);
const count = (list) => ({
  full: list.filter((x) => x.autoSummary && !x.autoSummary.limited).length,
  limited: list.filter((x) => x.autoSummary && x.autoSummary.limited).length,
  empty: list.filter((x) => x.autoSummary && !x.autoSummary.text).length,
});
console.log("autoSummary নিজের:", JSON.stringify(count(seed.stories.filter((s) => s.own))));
console.log("autoSummary বাইরের:", JSON.stringify(count(seed.stories.filter((s) => !s.own))));
console.log("autoSummary cluster:", JSON.stringify(count(seed.clusters)));
for (const c of clusters.slice(0, 5)) {
  const names = [...new Set(c.storyIds.map((id) => stories.find((s) => s.id === id)?.sourceName))];
  console.log(`  cluster (${names.join(" + ")}): ${c.title}`);
}
