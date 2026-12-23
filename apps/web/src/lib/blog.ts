// Blog rules shared by the public pages, the sitemap and the CRM editor (no I/O here).

/** Blog categories: `code` is stored in the database, `slug` is the public address (/en/blog/category/<slug>). */
export const BLOG_CATEGORIES = [
  { code: "news", slug: "real-estate-news" },
  { code: "investment", slug: "property-investment" },
  { code: "noida", slug: "noida" },
  { code: "lucknow", slug: "lucknow" },
  { code: "prayagraj", slug: "prayagraj" },
  { code: "buying_guide", slug: "home-buying-guides" },
  { code: "commercial", slug: "commercial-property" },
] as const;

export const BLOG_PAGE_SIZE = 12;

export const categoryBySlug = (slug: string) => BLOG_CATEGORIES.find((c) => c.slug === slug) ?? null;
/** Public path of a category; articles from before the blog may have a category without its own page. */
export function categoryPath(code: string): string | null {
  const c = BLOG_CATEGORIES.find((x) => x.code === code);
  return c ? `/blog/category/${c.slug}` : null;
}

/** Positive page number from ?page=; anything else is page 1. */
export function pageNumber(raw: string | undefined): number {
  return raw && /^[1-9]\d{0,3}$/.test(raw) ? Number(raw) : 1;
}

/** Page links to show: first, last, and the neighbours of the current page; null marks a gap. */
export function pageLinks(current: number, last: number): (number | null)[] {
  const keep = [...new Set([1, current - 1, current, current + 1, last])].filter((n) => n >= 1 && n <= last).sort((a, b) => a - b);
  return keep.flatMap((n, i) => (i > 0 && n - keep[i - 1] > 1 ? [null, n] : [n]));
}

export function readingMinutes(body: string): number {
  return Math.max(1, Math.round(body.split(/\s+/).filter(Boolean).length / 200));
}

/** URL slug suggestion from an English title. Empty for titles without Latin letters or digits. */
export function slugify(title: string): string {
  return title.normalize("NFKD").replace(/[\u0300-\u036f]/g, "").toLowerCase().replace(/&/g, " and ").replace(/['’]/g, "")
    .replace(/[^a-z0-9]+/g, "-").replace(/^-+|-+$/g, "").slice(0, 80).replace(/-+$/, "");
}

export const parseTags = (raw: string) => raw.split(/[,\n]/).map((t) => t.trim()).filter(Boolean);
