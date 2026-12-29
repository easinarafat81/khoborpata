// Local Node dev server — Worker-এর একই logic (src/app.js), memory state।
// চালানো: node dev/server.js           (seed.json থাকলে সেখান থেকে)
//         node dev/server.js --ingest  (আসল feed থেকে টাটকা ingestion)
// Admin token: ADMIN_TOKEN env দিলে admin API চালু; না দিলে বন্ধ (503)।
import { createServer } from "node:http";
import { readFile } from "node:fs/promises";
import { fileURLToPath } from "node:url";
import { dirname, join } from "node:path";
import { handleRequest } from "../src/app.js";
import { emptyState, memoryStore } from "../src/store.js";
import { enabledSources, ingestSources } from "../src/ingest.js";
import { buildClusters } from "../src/normalize.js";

const here = dirname(fileURLToPath(import.meta.url));
const state = emptyState();

async function loadSeed() {
  try {
    const seed = JSON.parse(await readFile(join(here, "..", "seed.json"), "utf8"));
    state.configVersion = seed.configVersion || 1;
    state.lastIngestionAt = seed.generatedAt || null; // seed তৈরির ingestion সময়
    state.seedGeneratedAt = seed.generatedAt || null; // API-তে তারিখ নির্দেশের জন্য
    state.stories = seed.stories;
    state.clusters = seed.clusters;
    for (const h of seed.health || []) state.health[h.sourceId] = h;
    for (const s of seed.sources) {
      const mine = state.sources.find((x) => x.id === s.id);
      if (mine) mine.enabled = s.enabled;
    }
    console.log(`seed.json থেকে ${seed.stories.length} খবর, ${seed.clusters.length} cluster লোড হয়েছে`);
    return true;
  } catch {
    return false;
  }
}

if (process.argv.includes("--ingest") || !(await loadSeed())) {
  console.log("আসল feed থেকে ingestion চলছে…");
  const { stories, health } = await ingestSources(enabledSources());
  state.stories = stories;
  state.clusters = buildClusters(stories);
  for (const h of health) {
    state.health[h.sourceId] = h;
    console.log(`  ${h.sourceId}: ${h.ok ? h.itemCount + " খবর" : "ব্যর্থ — " + h.error}`);
  }
  console.log(`মোট ${stories.length} খবর, ${state.clusters.length} cluster`);
}

const port = parseInt(process.env.PORT || "8787", 10);
const env = { ADMIN_TOKEN: process.env.ADMIN_TOKEN || "" };
createServer(async (req, res) => {
  const chunks = [];
  for await (const c of req) chunks.push(c);
  const request = new Request(`http://localhost:${port}${req.url}`, {
    method: req.method,
    headers: req.headers,
    body: ["GET", "HEAD"].includes(req.method) ? undefined : Buffer.concat(chunks),
  });
  const response = await handleRequest(request, state, env, memoryStore(state));
  res.writeHead(response.status, Object.fromEntries(response.headers));
  res.end(Buffer.from(await response.arrayBuffer()));
}).listen(port, () => {
  console.log(`KhoborPata dev API: http://localhost:${port}/api/home  admin: http://localhost:${port}/admin`);
  if (!env.ADMIN_TOKEN) console.log("ADMIN_TOKEN env নেই — admin API বন্ধ থাকবে (503)। উদাহরণ: ADMIN_TOKEN=local-test node dev/server.js");
});
