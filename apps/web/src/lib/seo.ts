import { BRAND } from "@/lib/brand";
import type { Metadata } from "next";

/**
 * Public origin of the website. SITE_URL is set on the server; while the image is built only NEXT_PUBLIC_SITE_URL exists
 * (pages prerendered then, such as the first sitemap, must not carry localhost links). Local default for development.
 */
export function siteUrl(): string {
  return (process.env.SITE_URL ?? process.env.NEXT_PUBLIC_SITE_URL ?? "http://localhost:3000").replace(/\/+$/, "");
}

export type MetaOptions = {
  noindex?: boolean; ogType?: "website" | "article"; paths?: Partial<Record<"en" | "hi", string>>;
  /** Sharing image instead of the brand image (an article's featured image). */
  image?: { url: string; alt: string };
  /** The page was first published at another address: search engines are pointed there and no hreflang is sent. */
  canonical?: string;
  article?: { publishedTime: string; modifiedTime: string; authors: string[]; section: string; tags: string[] };
};

/**
 * Page metadata with canonical URL, English/Hindi alternates (hreflang, x-default = English) and Open Graph.
 * `path` is the part after the language prefix, e.g. "/properties".
 */
export function pageMeta(lang: string, path: string, title: string, description: string,
  opts: MetaOptions = {}): Metadata {
  // Detail pages pass their per-language paths: a language without a translation gets no hreflang (never a 404 link).
  const paths: Partial<Record<"en" | "hi", string>> = opts.paths ?? { en: path, hi: path };
  const url = (l: string) => `${siteUrl()}/${l}${paths[l as "en" | "hi"] ?? path}`;
  const languages: Record<string, string> = {};
  for (const l of ["en", "hi"] as const) if (typeof paths[l] === "string") languages[l] = url(l);   // "" = home page
  if (typeof paths.en === "string") languages["x-default"] = url("en");
  const other = lang === "hi" ? "en" : "hi";
  return {
    title,
    description,
    metadataBase: new URL(siteUrl()),
    alternates: opts.canonical ? { canonical: opts.canonical } : { canonical: url(lang), languages },
    openGraph: {
      ...(opts.article ? { type: "article" as const, ...opts.article } : { type: opts.ogType ?? "website" }), url: url(lang), title, description, siteName: BRAND.name.en,
      locale: lang === "hi" ? "hi_IN" : "en_IN", alternateLocale: typeof paths[other] === "string" ? [other === "hi" ? "hi_IN" : "en_IN"] : [],
      // brand sharing image (app/opengraph-image.png); a page's own metadata may replace it
      images: [opts.image ?? { url: "/opengraph-image.png", width: 1200, height: 630, alt: `${BRAND.name.en} — ${BRAND.tagline}` }],
    },
    twitter: { card: "summary_large_image", title, description, images: [opts.image ?? "/twitter-image.png"] },
    robots: opts.noindex ? { index: false, follow: true } : opts.article ? { index: true, follow: true, "max-image-preview": "large" } : undefined,
  };
}

/** JSON-LD script props; content is serialised safely (no "</script>" injection). */
export function jsonLd(data: unknown): { type: string; dangerouslySetInnerHTML: { __html: string } } {
  return { type: "application/ld+json", dangerouslySetInnerHTML: { __html: JSON.stringify(data).replace(/</g, "\\u003c") } };
}

/** Breadcrumb structured data from [label, path] pairs (paths include the language). */
export function breadcrumbLd(items: [string, string][]) {
  return {
    "@context": "https://schema.org", "@type": "BreadcrumbList",
    itemListElement: items.map(([name, path], i) => ({ "@type": "ListItem", position: i + 1, name, item: `${siteUrl()}${path}` })),
  };
}

/**
 * pageMeta with the director's published SEO override for this page (CRM -> Website content -> SEO), if any.
 * Overrides exist only for the fixed list of main pages; everything else keeps its built-in title/description.
 */
export async function seoMeta(lang: string, path: string, title: string, description: string, opts: MetaOptions = {}): Promise<Metadata> {
  const { getSiteBlocks } = await import("./api");
  const o = (await getSiteBlocks(lang)).seo[path];
  return pageMeta(lang, path, o?.title ?? title, o?.description ?? description, opts);
}
