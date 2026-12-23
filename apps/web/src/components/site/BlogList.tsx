import type { Metadata } from "next";
import Link from "next/link";
import { notFound } from "next/navigation";
import { getExtraDictionary } from "@/i18n/extra";
import { getSiteDictionary } from "@/i18n/site";
import type { Lang } from "@/i18n/dictionaries";
import { getArticleCategories, getArticles } from "@/lib/api";
import { BLOG_CATEGORIES, BLOG_PAGE_SIZE, categoryPath, pageLinks, pageNumber } from "@/lib/blog";
import { breadcrumbLd, jsonLd, pageMeta, seoMeta } from "@/lib/seo";
import { ArticleCard } from "./ArticleCard";
import { PageHero } from "./PageHero";
import { Arrow, btn } from "./ui";

export type BlogSearch = Record<string, string | string[] | undefined>;

/** Search parameters the listing understands; tracking parameters and anything else are ignored. */
function read(sp: BlogSearch) {
  const one = (k: string) => { const v = sp[k]; return (Array.isArray(v) ? v[0] : v)?.trim() || undefined; };
  const kind = one("kind");
  return { q: one("q")?.slice(0, 80), tag: one("tag")?.slice(0, 40), kind: kind === "article" || kind === "video" ? kind : undefined, page: pageNumber(one("page")) };
}

/** Published articles per language in the category (or in the whole blog). */
async function totals(category?: string) {
  const rows = (await getArticleCategories()).filter((c) => !category || c.category === category);
  return { en: rows.reduce((n, c) => n + c.en, 0), hi: rows.reduce((n, c) => n + c.hi, 0) };
}

/**
 * Main and category listings are indexable once they hold an article; search, tag and type results never are.
 * Pages 2 and up are their own canonical address, and hreflang points only to a language that has articles.
 */
export async function blogListMeta(lang: Lang, category: string | undefined, sp: BlogSearch): Promise<Metadata> {
  const x = getExtraDictionary(lang).insights;
  const { q, tag, kind, page } = read(sp);
  const base = category ? categoryPath(category)! : "/blog";
  const n = await totals(category);
  const text = category ? x.categoryPages[category] : { title: x.metaTitle, sub: x.sub };
  const path = page > 1 ? `${base}?page=${page}` : base;
  const title = page > 1 ? `${text.title} – ${x.page.replace("{n}", String(page))}` : text.title;
  const opts = {
    noindex: !!(q || tag || kind) || n[lang] === 0,
    paths: page > 1 ? {} : { ...(n.en > 0 ? { en: base } : {}), ...(n.hi > 0 ? { hi: base } : {}) },
  };
  return category || page > 1 ? pageMeta(lang, path, title, text.sub, opts) : seoMeta(lang, path, title, text.sub, opts);
}

/** Blog listing: category navigation, search, lead article, numbered pages. Only public articles are ever returned. */
export async function BlogList({ lang, category, searchParams }: { lang: Lang; category?: string; searchParams: BlogSearch }) {
  const s = getSiteDictionary(lang);
  const extra = getExtraDictionary(lang);
  const x = extra.insights;
  const { q, tag, kind, page } = read(searchParams);
  const base = `/${lang}${category ? categoryPath(category) : "/blog"}`;
  const filtered = !!(q || tag || kind);
  const [{ items, total }, featured, counts] = await Promise.all([
    getArticles(lang, { category, kind, q, tag, limit: BLOG_PAGE_SIZE, offset: (page - 1) * BLOG_PAGE_SIZE }, true),
    !filtered && !category && page === 1 ? getArticles(lang, { featured: true, limit: 1 }) : null,
    getArticleCategories(),
  ]);
  const last = Math.max(1, Math.ceil(total / BLOG_PAGE_SIZE));
  if (page > last) notFound();
  // The first page opens with the featured article, or with the newest one.
  const lead = !filtered && page === 1 ? (featured?.items[0] ?? items[0]) : undefined;
  const rest = items.filter((a) => a.id !== lead?.id);
  const href = (n: number) => {
    const p = new URLSearchParams();
    for (const [k, v] of Object.entries({ q, tag, kind, page: n > 1 ? String(n) : undefined })) if (v) p.set(k, v);
    return p.size ? `${base}?${p}` : base;
  };
  const text = category ? x.categoryPages[category] : { title: x.title, sub: x.sub };
  const withArticles = BLOG_CATEGORIES.filter((c) => c.code === category || counts.some((n) => n.category === c.code && n[lang] > 0));
  const chip = (active: boolean) => `inline-flex min-h-11 items-center border-b-2 px-1 text-sm transition-colors ${active ? "border-gold-600 font-semibold text-navy" : "border-transparent text-muted hover:border-navy/30 hover:text-navy"}`;
  const pager = "inline-flex min-h-11 min-w-11 items-center justify-center gap-2 border px-3 text-sm";
  const crumbs = category ? [{ label: x.nav, href: `/${lang}/blog` }, { label: x.categories[category] }] : [{ label: x.nav }];
  return (
    <>
      <script {...jsonLd(breadcrumbLd([[s.detail.home, `/${lang}`], [x.nav, `/${lang}/blog`], ...(category ? [[x.categories[category], base] as [string, string]] : [])]))} />
      <PageHero lang={lang} home={s.detail.home} breadcrumbLabel={s.detail.breadcrumb} crumbs={crumbs} eyebrow={x.eyebrow} title={text.title} sub={text.sub}>
        <form action={base} method="get" role="search" className="mt-8 flex max-w-xl gap-2">
          <label className="sr-only" htmlFor="blog-q">{x.search}</label>
          <input id="blog-q" name="q" type="search" defaultValue={q} maxLength={80} placeholder={x.search}
            className="min-h-12 min-w-0 flex-1 border border-navy/15 bg-white px-4 text-base focus:border-gold-600 focus:outline-none" />
          <button className={`${btn.navy} shrink-0`}>{x.searchButton}</button>
        </form>
      </PageHero>
      <section className="mx-auto max-w-7xl px-4 py-10 sm:px-6 lg:px-8 lg:py-14">
        {withArticles.length > 0 && (
          <nav aria-label={extra.staff.category} data-testid="blog-categories" className="flex flex-wrap gap-x-6 gap-y-1 border-b border-navy/10 pb-3">
            <Link href={`/${lang}/blog`} aria-current={!category ? "page" : undefined} className={chip(!category)}>{x.all}</Link>
            {withArticles.map((c) => <Link key={c.code} href={`/${lang}${categoryPath(c.code)}`} aria-current={category === c.code ? "page" : undefined} className={chip(category === c.code)}>{x.categories[c.code]}</Link>)}
          </nav>
        )}
        {filtered && (
          <p role="status" className="mt-8 flex flex-wrap items-center gap-x-4 gap-y-1">
            <span className="font-display text-2xl font-semibold">{q ? x.results.replace("{q}", q) : tag ? x.tagged.replace("{tag}", tag) : kind === "video" ? x.videos : x.articles} ({total})</span>
            <Link href={base} className={btn.text}>{x.clear}</Link>
          </p>
        )}
        {items.length === 0 ? (
          <p className="mt-10 border border-dashed border-navy/20 bg-white px-6 py-14 text-center text-muted">{filtered ? x.empty : x.emptyBlog}</p>
        ) : (
          <ul className="mt-8 grid gap-6 sm:grid-cols-2 lg:grid-cols-3" data-testid="blog-articles">
            {lead && <ArticleCard a={lead} lang={lang} x={extra} headingLevel="h2" large preload />}
            {rest.map((a) => <ArticleCard key={a.id} a={a} lang={lang} x={extra} headingLevel="h2" />)}
          </ul>
        )}
        {last > 1 && (
          <nav aria-label={x.pages} data-testid="blog-pages" className="mt-12 flex flex-wrap items-center justify-center gap-2">
            {page > 1 && <Link href={href(page - 1)} rel="prev" className={`${pager} border-navy/20 hover:border-navy`}><Arrow className="size-4 rotate-180" />{x.prev}</Link>}
            {pageLinks(page, last).map((n, i) => n === null ? <span key={`gap-${i}`} aria-hidden className="px-1 text-muted">…</span>
              : <Link key={n} href={href(n)} aria-label={x.page.replace("{n}", String(n))} aria-current={n === page ? "page" : undefined}
                  className={`${pager} ${n === page ? "border-navy bg-navy text-ivory" : "border-navy/20 hover:border-navy"}`}>{n}</Link>)}
            {page < last && <Link href={href(page + 1)} rel="next" className={`${pager} border-navy/20 hover:border-navy`}>{x.next}<Arrow className="size-4" /></Link>}
          </nav>
        )}
      </section>
    </>
  );
}
