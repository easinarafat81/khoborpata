-- খবরপাতা D1 schema (আলাদা নতুন database: khoborpata-db)
-- চালানো (নতুন DB হলে; live DB-তে ইতিমধ্যে চলেছে): npx wrangler d1 execute khoborpata-db --remote --file=schema.sql

CREATE TABLE IF NOT EXISTS meta (
  key TEXT PRIMARY KEY,
  value TEXT
);
INSERT OR IGNORE INTO meta(key, value) VALUES ('config_version', '1');
-- Workers AI সামারি toggle (admin config, default off = '0')
INSERT OR IGNORE INTO meta(key, value) VALUES ('ai_summary', '0');
-- App update manifest (JSON; default apkUrl null = update নেই — বানানো update নয়।
-- versionCode/versionName বর্তমান android build.gradle.kts অনুযায়ী; admin API দিয়ে বদলায়।
-- আগের তৈরি DB-তে এই সারি না থাকলেও code default ব্যবহার করে, admin বদলে সারি তৈরি হয়।)
INSERT OR IGNORE INTO meta(key, value) VALUES
  ('app_update', '{"versionCode":5,"versionName":"1.3.0","apkUrl":null,"notes":"","mandatory":false}');

CREATE TABLE IF NOT EXISTS sources (
  id TEXT PRIMARY KEY,
  enabled INTEGER NOT NULL DEFAULT 1,
  health_ok INTEGER,
  health_items INTEGER,
  health_error TEXT,
  last_attempt_at TEXT,
  last_success_at TEXT,
  latest_item_at TEXT
);

CREATE TABLE IF NOT EXISTS stories (
  id TEXT PRIMARY KEY,
  source_id TEXT NOT NULL,
  source_name TEXT NOT NULL,
  title TEXT NOT NULL,
  summary TEXT,               -- বাইরের খবরে সর্বোচ্চ ~২৮০ অক্ষর
  image_url TEXT,
  url TEXT NOT NULL,          -- মূল খবরের লিংক
  published_at TEXT,          -- Asia/Dhaka ISO (+06:00)
  category TEXT NOT NULL,
  district TEXT,
  own INTEGER NOT NULL DEFAULT 0,
  body_text TEXT,             -- শুধু নিজের সাইটের লেখা; বাইরের খবরে সবসময় NULL
  raw_category TEXT,
  taken_down INTEGER NOT NULL DEFAULT 0,
  auto_summary TEXT,          -- JSON cache: {text,bullets[],limited,method}
  summary_hash TEXT           -- title+summary/body hash; বদলালে সামারি আবার তৈরি
);
-- আগের তৈরি table-এ column না থাকলে:
-- ALTER TABLE stories ADD COLUMN auto_summary TEXT;
-- ALTER TABLE stories ADD COLUMN summary_hash TEXT;
CREATE INDEX IF NOT EXISTS idx_stories_published ON stories(published_at DESC);
CREATE INDEX IF NOT EXISTS idx_stories_category ON stories(category, published_at DESC);
CREATE INDEX IF NOT EXISTS idx_stories_source ON stories(source_id, published_at DESC);

CREATE TABLE IF NOT EXISTS clusters (
  id TEXT PRIMARY KEY,
  title TEXT NOT NULL,
  story_ids TEXT NOT NULL,    -- JSON array
  first_at TEXT,
  latest_at TEXT,
  source_count INTEGER,
  auto_summary TEXT           -- JSON cache: যৌথ সামারি {text,bullets[],limited,method}
);
-- ALTER TABLE clusters ADD COLUMN auto_summary TEXT;
CREATE INDEX IF NOT EXISTS idx_clusters_latest ON clusters(latest_at DESC);

CREATE TABLE IF NOT EXISTS push_queue (
  id TEXT PRIMARY KEY,
  title TEXT NOT NULL,
  body TEXT,
  target TEXT,
  story_id TEXT,
  status TEXT NOT NULL DEFAULT 'queued_fcm_pending',  -- FCM এলে sent/failed হবে
  created_at TEXT
);
