// হালকা RSS 2.0 / Atom / Google News sitemap parser — বাইরের dependency ছাড়া।
// সীমাবদ্ধতা: সুগঠিত feed XML ধরে regex-ভিত্তিক; ভাঙা XML-এ item বাদ পড়তে পারে (health-এ ধরা পড়ে)।

const ENTITIES = {
  amp: "&", lt: "<", gt: ">", quot: '"', apos: "'", nbsp: " ",
  "#39": "'", "#x27": "'", "#8217": "’", "#8216": "‘", "#8220": "“", "#8221": "”",
  "#8211": "–", "#8212": "—", "#8230": "…",
};

export function decodeEntities(s = "") {
  return String(s)
    .replace(/<!\[CDATA\[([\s\S]*?)\]\]>/g, "$1")
    .replace(/&(#x?[0-9a-fA-F]+|[a-zA-Z]+);/g, (m, e) => {
      if (ENTITIES[e] != null) return ENTITIES[e];
      if (e[0] === "#") {
        const n = e[1] === "x" || e[1] === "X" ? parseInt(e.slice(2), 16) : parseInt(e.slice(1), 10);
        if (Number.isFinite(n) && n > 0 && n < 0x110000) return String.fromCodePoint(n);
      }
      return m;
    });
}

export function stripHtml(s = "") {
  return decodeEntities(
    String(s)
      .replace(/<script[\s\S]*?<\/script>/gi, " ")
      .replace(/<style[\s\S]*?<\/style>/gi, " ")
      .replace(/<\/(p|div|li|h[1-6]|tr|td|th|blockquote)>/gi, "\n")
      .replace(/<br\s*\/?>/gi, "\n")
      .replace(/<[^>]+>/g, " ")
  )
    .replace(/[ \t ]+/g, " ")
    .replace(/\n\s*\n+/g, "\n\n")
    .trim();
}

function tagText(block, names) {
  for (const name of names) {
    const re = new RegExp(`<${name}(?:\\s[^>]*)?>([\\s\\S]*?)</${name}>`, "i");
    const m = block.match(re);
    if (m && m[1].trim()) return decodeEntities(m[1]).trim();
  }
  return "";
}

function allTagText(block, name) {
  const out = [];
  const re = new RegExp(`<${name}(?:\\s[^>]*)?>([\\s\\S]*?)</${name}>`, "gi");
  let m;
  while ((m = re.exec(block))) {
    const v = decodeEntities(m[1]).trim();
    if (v) out.push(v);
  }
  return out;
}

function attr(block, tag, attrName) {
  const re = new RegExp(`<${tag}\\b[^>]*\\b${attrName}\\s*=\\s*"([^"]+)"`, "i");
  const m = block.match(re) || block.match(new RegExp(`<${tag}\\b[^>]*\\b${attrName}\\s*=\\s*'([^']+)'`, "i"));
  return m ? decodeEntities(m[1]).trim() : "";
}

function firstImage(block, htmlFields) {
  const candidates = [
    attr(block, "media:content", "url"),
    attr(block, "media:thumbnail", "url"),
    attr(block, "enclosure", "url"),
    tagText(block, ["image:loc", "media:content"]),
  ];
  for (const c of candidates)
    if (/^https?:\/\//i.test(c) && !/\.(mp4|mp3|mov|webm|m4a)($|\?)/i.test(c)) return c;
  for (const html of htmlFields) {
    const m = String(html || "").match(/<img\b[^>]*\bsrc\s*=\s*"([^"]+)"/i) ||
      String(html || "").match(/<img\b[^>]*\bsrc\s*=\s*'([^']+)'/i);
    if (m) return decodeEntities(m[1]).trim();
  }
  return null;
}

/** RSS/Atom -> [{title,url,summaryRaw,bodyRaw,imageUrl,publishedRaw,categories[]}] */
export function parseFeed(xml) {
  const text = String(xml || "");
  const items = [];
  const blocks = text.match(/<item\b[\s\S]*?<\/item>/gi) || text.match(/<entry\b[\s\S]*?<\/entry>/gi) || [];
  for (const block of blocks) {
    const title = stripHtml(tagText(block, ["title"]));
    let url = tagText(block, ["link"]);
    if (!url || !/^https?:/i.test(url)) url = attr(block, "link", "href") || url;
    if (!title || !/^https?:\/\//i.test(url)) continue;
    const description = tagText(block, ["description", "summary"]);
    const body = tagText(block, ["content:encoded", "content"]);
    items.push({
      title,
      url,
      summaryRaw: description,
      bodyRaw: body || description,
      imageUrl: firstImage(block, [body, description]),
      publishedRaw: tagText(block, ["pubDate", "dc:date", "published", "updated", "date"]),
      categories: [
        ...allTagText(block, "category"),
        ...[...block.matchAll(/<category\b[^>]*\bterm\s*=\s*"([^"]+)"/gi)].map((m) => decodeEntities(m[1])),
      ],
    });
  }
  return items;
}

/** News sitemap -> একই আকার; sitemap index হলে {index:[loc...]} */
export function parseSitemap(xml) {
  const text = String(xml || "");
  if (/<sitemapindex[\s>]/i.test(text)) {
    const locs = [...text.matchAll(/<sitemap\b[\s\S]*?<loc>([\s\S]*?)<\/loc>[\s\S]*?<\/sitemap>/gi)]
      .map((m) => decodeEntities(m[1]).trim());
    return { index: locs, items: [] };
  }
  const items = [];
  const blocks = text.match(/<url\b[\s\S]*?<\/url>/gi) || [];
  for (const block of blocks) {
    const url = tagText(block, ["loc"]);
    const title = stripHtml(tagText(block, ["news:title", "title"]));
    if (!title || !/^https?:\/\//i.test(url)) continue; // headline ছাড়া sitemap entry নেওয়া হয় না
    items.push({
      title,
      url,
      summaryRaw: "", // sitemap-এ summary থাকে না — বানানো হবে না
      bodyRaw: "",
      imageUrl: firstImage(block, []),
      publishedRaw: tagText(block, ["news:publication_date", "lastmod"]),
      categories: tagText(block, ["news:keywords"]).split(",").map((s) => s.trim()).filter(Boolean),
    });
  }
  return { index: null, items };
}
