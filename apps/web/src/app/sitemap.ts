import type { MetadataRoute } from "next";
import { getArticleCategories, getArticles, getLocations, getProjects, getSiteBlocks, searchProperties, type ArticleSummary, type PropertySummary } from "@/lib/api";
import { categoryPath } from "@/lib/blog";
import { citySlug } from "@/lib/site";
import { siteUrl } from "@/lib/seo";

// The build has no API, so a new image starts with the main pages only; the first visits after deployment refresh it.
export const revalidate = 600;

const STATIC = ["", "/about", "/properties", "/residential", "/commercial", "/plots", "/projects", "/channel-partner", "/list-your-property", "/contact", "/privacy", "/terms"];

/** Public pages in both languages with hreflang alternates; listings and projects from the live public API. */
export default async function sitemap(): Promise<MetadataRoute.Sitemap> {
  const base = siteUrl();
  // One entry per language: every language version is listed itself and names both versions.
  const entry = (lang: string, path: string, priority: number): MetadataRoute.Sitemap[number] => ({
    url: `${base}/${lang}${path}`, priority, changeFrequency: "weekly",
    alternates: { languages: { en: `${base}/en${path}`, hi: `${base}/hi${path}` } },
  });
  const out: MetadataRoute.Sitemap = STATIC.flatMap((p) => ["en", "hi"].map((l) => entry(l, p, p === "" ? 1 : 0.7)));
  // Founder profile: English only until a reviewed Hindi translation exists (the Hindi page is noindex).
  out.push({ url: `${base}/en/about/founder`, priority: 0.6, changeFrequency: "monthly", alternates: { languages: { en: `${base}/en/about/founder` } } });
  try {
    // Walk every page of English listings (each listing has its own slug per language).
    for (const lang of ["en", "hi"] as const) {
      let cursor: string | undefined;
      const seen: PropertySummary[] = [];
      for (let i = 0; i < 40; i++) {
        const page = await searchProperties(lang, { limit: "50", cursor });
        seen.push(...page.items);
        if (!page.nextCursor) break;
        cursor = page.nextCursor;
      }
      for (const p of seen) out.push({ url: `${base}/${lang}/properties/${p.slug}`, priority: 0.8, changeFrequency: "daily" });
      for (let offset = 0; offset < 2400; offset += 24) {
        const page = await getProjects(lang, { limit: 24, offset });
        for (const p of page.items) out.push({ url: `${base}/${lang}/projects/${p.slug}`, priority: 0.8, changeFrequency: "weekly" });
        if (offset + 24 >= page.total) break;
      }
      // City pages exist only for cities with published listings (no empty SEO pages).
      for (const city of new Set((await getLocations(lang)).map((l) => l.city))) out.push({ url: `${base}/${lang}/locations/${citySlug(city)}`, priority: 0.7, changeFrequency: "weekly" });
      // Careers only while the director has published it (unpublished/draft CMS content is never listed).
      if ((await getSiteBlocks(lang)).careers) out.push({ url: `${base}/${lang}/careers`, priority: 0.4, changeFrequency: "weekly" });
    }
    out.push(...await blogEntries(base));
  } catch (e) {
    // API unreachable: fail instead of caching an incomplete sitemap for an hour. With ISR the last complete sitemap
    // keeps being served; at build time (no API) only the static pages are listed.
    if (process.env.NEXT_PHASE !== "phase-production-build") throw e;
  }
  return out;
}

/**
 * Blog: public articles with their real last change, and the listing and category pages that hold articles. hreflang
 * names only existing translations. An article whose canonical address is another website is left out.
 */
async function blogEntries(base: string): Promise<MetadataRoute.Sitemap> {
  const langs = ["en", "hi"] as const;
  const out: MetadataRoute.Sitemap = [];
  const pages = (paths: Partial<Record<"en" | "hi", string>>, rest: Partial<MetadataRoute.Sitemap[number]>) => {
    const languages = Object.fromEntries(Object.entries(paths).map(([l, p]) => [l, `${base}/${l}${p}`]));
    for (const url of Object.values(languages)) out.push({ url, ...rest, alternates: { languages } });
  };
  const counts = await getArticleCategories();
  const listing = (path: string, rows: typeof counts) =>
    pages(Object.fromEntries(langs.filter((l) => rows.some((r) => r[l] > 0)).map((l) => [l, path])), { priority: 0.6, changeFrequency: "weekly" });
  listing("/blog", counts);
  for (const c of counts) { const p = categoryPath(c.category); if (p) listing(p, [c]); }

  const byId = new Map<string, Partial<Record<"en" | "hi", ArticleSummary>>>();
  for (const lang of langs) {
    for (let offset = 0; offset < 2400; offset += 24) {
      const page = await getArticles(lang, { limit: 24, offset }, true);
      for (const a of page.items) byId.set(a.id, { ...byId.get(a.id), [lang]: a });
      if (offset + 24 >= page.total) break;
    }
  }
  for (const tr of byId.values()) {
    const own = langs.flatMap((l) => { const a = tr[l]; return a && !a.canonicalUrl ? [[l, a] as const] : []; });
    if (own.length === 0) continue;
    pages(Object.fromEntries(own.map(([l, a]) => [l, `/blog/${a.slug}`])), { lastModified: own[0][1].updatedAt, priority: 0.7, changeFrequency: "monthly" });
  }
  return out;
}
