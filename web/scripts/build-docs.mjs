// Renders docs/site/**/*.md into src/docs.generated.json. Raw HTML in the sources is escaped, never passed through.
import { readdirSync, readFileSync, writeFileSync, statSync, copyFileSync, existsSync, mkdirSync } from "node:fs";
import { dirname, join, relative } from "node:path";
import { fileURLToPath } from "node:url";
import { Marked } from "marked";

const root = join(dirname(fileURLToPath(import.meta.url)), "..");
const src = join(root, "..", "docs", "site");
const esc = (s) => s.replace(/&/g, "&amp;").replace(/</g, "&lt;").replace(/>/g, "&gt;").replace(/"/g, "&quot;");
const slugify = (s) => s.toLowerCase().replace(/[^a-z0-9]+/g, "-").replace(/^-|-$/g, "");

const marked = new Marked({ gfm: true, renderer: {
  html: ({ text }) => esc(text),                                   // no raw HTML from Markdown
  heading({ tokens, depth }) { const t = this.parser.parseInline(tokens); return `<h${depth} id="${slugify(tokens.map((x) => x.raw ?? "").join(""))}">${t}</h${depth}>\n`; },
  link({ href, title, tokens }) {
    const text = this.parser.parseInline(tokens);
    if (!/^(https:\/\/|#|mailto:)/.test(href)) return text;         // only https, in-page and mailto links
    const ext = href.startsWith("https://");
    return `<a href="${esc(href)}"${title ? ` title="${esc(title)}"` : ""}${ext ? ' rel="noopener noreferrer" target="_blank"' : ""}>${text}</a>`;
  },
  image: ({ text }) => esc(text),                                   // no remote images
} });

function walk(d) { return readdirSync(d).flatMap((n) => { const p = join(d, n); return statSync(p).isDirectory() ? walk(p) : p.endsWith(".md") ? [p] : []; }); }

const SECTIONS = ["Start here", "Using the tools", "Radio reference", "Reverse engineering", "Project"];
const pages = [];
// (file, front matter to use when the file has none) -- the share format spec is documented once, in docs/share-format.md
const files = [...(existsSync(src) ? walk(src) : []).map((f) => [f, null]),
  [join(src, "..", "share-format.md"), { title: "QR share format", section: "Radio reference", order: "7", slug: "share-format" }]];
for (const [file, fallback] of files) {
  const raw = readFileSync(file, "utf8");
  const m = /^---\n([\s\S]*?)\n---\n/.exec(raw);
  const meta = fallback ?? Object.fromEntries((m?.[1] ?? "").split("\n").filter(Boolean).map((l) => { const i = l.indexOf(":"); return [l.slice(0, i).trim(), l.slice(i + 1).trim()]; }));
  const body = fallback ? raw : m ? raw.slice(m[0].length) : raw;
  const slug = meta.slug || slugify(relative(src, file).replace(/\.md$/, ""));
  if (!SECTIONS.includes(meta.section)) throw new Error(`${file}: unknown section ${JSON.stringify(meta.section)}`);
  pages.push({ slug, title: meta.title || slug, section: meta.section, order: Number(meta.order || 100), html: marked.parse(body) });
}
pages.sort((a, b) => SECTIONS.indexOf(a.section) - SECTIONS.indexOf(b.section) || a.order - b.order);
// every in-site link must resolve, so a renamed page can't leave a dead link behind
const slugs = new Set(pages.map((p) => p.slug));
const dup = pages.map((p) => p.slug).filter((x, i, a) => a.indexOf(x) !== i);
if (dup.length) throw new Error(`duplicate page slug(s): ${dup.join(", ")}`);
const bad = pages.flatMap((p) => [...p.html.matchAll(/href="#\/docs\/([^"]*)"/g)].filter((x) => !slugs.has(x[1])).map((x) => `${p.slug} -> ${x[1]}`));
if (bad.length) throw new Error(`broken documentation links:\n  ${bad.join("\n  ")}`);
writeFileSync(join(root, "src", "docs.generated.json"), JSON.stringify(pages));
console.log(`docs: ${pages.length} page(s)`);

// the demo radio image is the fictional test codeplug shared with the other apps
const demo = join(root, "..", "vectors", "synthetic.img");
mkdirSync(join(root, "public"), { recursive: true });
if (existsSync(demo)) copyFileSync(demo, join(root, "public", "demo.img"));
