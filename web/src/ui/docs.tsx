import docs from "../docs.generated.json";

interface DocPage { slug: string; title: string; section: string; order: number; html: string }
const pages = docs as DocPage[];
const sections = [...new Set(pages.map((p) => p.section))];

/** Documentation pages are rendered from Markdown in this repository at build time (raw HTML in the source is escaped). */
export function Docs({ slug }: { slug: string }) {
  const page = pages.find((p) => p.slug === slug) ?? pages[0];
  return (
    <div class="docs">
      <nav aria-label="Documentation">
        {sections.map((s) => (
          <div key={s}><h4>{s}</h4>{pages.filter((p) => p.section === s).sort((a, b) => a.order - b.order).map((p) => <a key={p.slug} href={`#/docs/${p.slug}`} aria-current={p.slug === page.slug ? "page" : undefined}>{p.title}</a>)}</div>
        ))}
      </nav>
      <article class="prose" dangerouslySetInnerHTML={{ __html: page.html }} />
    </div>
  );
}
export const firstDoc = () => pages[0]?.slug ?? "";
