import type { Metadata } from "next";
import Image from "next/image";
import Link from "next/link";
import { notFound, permanentRedirect, redirect } from "next/navigation";
import { ArticleCard, fmtDate } from "@/components/site/ArticleCard";
import { ArticleText } from "@/components/site/ArticleText";
import { CopyLink, LiteYouTube } from "@/components/site/InsightsParts";
import { Arrow, Eyebrow } from "@/components/site/ui";
import { isLang, type Lang } from "@/i18n/dictionaries";
import { getExtraDictionary } from "@/i18n/extra";
import { getSiteDictionary } from "@/i18n/site";
import { findSlugs, getArticle, getLocations } from "@/lib/api";
import { describeArticle, tableOfContents } from "@/lib/articleText";
import { categoryPath, readingMinutes } from "@/lib/blog";
import { BRAND } from "@/lib/brand";
import { breadcrumbLd, jsonLd, pageMeta, siteUrl } from "@/lib/seo";
import { cityLabel, citySlug } from "@/lib/site";

type Props = { params: Promise<{ lang: string; slug: string }> };

export async function generateMetadata({ params }: Props): Promise<Metadata> {
  const { lang, slug } = await params;
  if (!isLang(lang)) return {};
  const d = await getArticle(lang, slug);
  if (!d) return {};
  const a = d.article;
  const m = pageMeta(lang, `/blog/${slug}`, d.seoTitle ?? a.title, describeArticle(d.metaDescription, a.excerpt, d.body), {
    paths: { ...(d.slugs.en ? { en: `/blog/${d.slugs.en}` } : {}), ...(d.slugs.hi ? { hi: `/blog/${d.slugs.hi}` } : {}) },
    canonical: a.canonicalUrl ?? undefined,
    image: a.coverImage ? { url: a.coverImage, alt: a.coverAlt ?? a.title } : undefined,
    article: { publishedTime: a.publishedAt, modifiedTime: a.updatedAt, authors: [a.authorName], section: getExtraDictionary(lang).insights.categories[a.category] ?? a.category, tags: a.tags },
  });
  // An SEO title written by the editor is used exactly as written, without the brand suffix.
  return d.seoTitle ? { ...m, title: { absolute: d.seoTitle } } : m;
}

/** Onward links that fit the article's topic. A city page is linked only while it exists (it has listings). */
async function exploreLinks(lang: Lang, category: string, x: ReturnType<typeof getExtraDictionary>["insights"]["explore"]): Promise<[string, string][]> {
  const links: [string, string][] = [];
  const city = (await getLocations(lang).catch(() => [])).find((l) => citySlug(l.city) === category)?.city;
  if (city) links.push([`/locations/${citySlug(city)}`, x.city.replace("{city}", cityLabel(city, lang))]);
  if (category === "commercial") links.push(["/commercial", x.commercial]);
  if (category === "buying_guide") links.push(["/residential", x.residential]);
  if (category === "news" || category === "investment") links.push(["/projects", x.projects]);
  return [...links, ["/properties", x.properties], ["/contact", x.contact]];
}

export default async function BlogArticlePage({ params }: Props) {
  const { lang, slug } = await params;
  if (!isLang(lang)) notFound();
  const d = await getArticle(lang, slug);
  if (!d) {
    // An earlier address of an article, or a slug from the other language (language switch, shared link). Unknown and
    // unpublished articles stay 404.
    const other = await findSlugs("articles", slug);
    if (!other || (!other.en && !other.hi)) notFound();
    const target = other[lang] ? `/${lang}/blog/${other[lang]}` : other.en ? `/en/blog/${other.en}` : `/hi/blog/${other.hi}`;
    if (other[lang] && !Object.values(other).includes(slug)) permanentRedirect(target);
    redirect(target);
  }
  const s = getSiteDictionary(lang);
  const extra = getExtraDictionary(lang);
  const x = extra.insights;
  const a = d.article;
  const url = `${siteUrl()}/${lang}/blog/${slug}`;
  const category = x.categories[a.category] ?? a.category;
  const catPath = categoryPath(a.category);
  const crumbs: [string, string][] = [[s.detail.home, `/${lang}`], [x.nav, `/${lang}/blog`], ...(catPath ? [[category, `/${lang}${catPath}`] as [string, string]] : [])];
  const toc = tableOfContents(d.body);
  const explore = await exploreLinks(lang, a.category, x.explore);
  const updated = fmtDate(a.updatedAt, lang) !== fmtDate(a.publishedAt, lang);
  const publisher = { "@type": "Organization", name: BRAND.name.en, url: siteUrl(), logo: { "@type": "ImageObject", url: `${siteUrl()}/icon.png` } };
  const description = describeArticle(d.metaDescription, a.excerpt, d.body);
  const main = a.kind === "video" && a.youtubeId
    ? { "@type": "VideoObject", name: a.title, description, uploadDate: a.publishedAt, thumbnailUrl: [a.coverImage ?? `https://i.ytimg.com/vi/${a.youtubeId}/hqdefault.jpg`],
        embedUrl: `https://www.youtube-nocookie.com/embed/${a.youtubeId}`, inLanguage: lang }
    : { "@type": "Article", headline: a.title, description, image: [a.coverImage ?? `${siteUrl()}/opengraph-image.png`],
        // a team or company by-line is an organisation, not a person
        author: { "@type": /unavora|यूनावोरा/i.test(a.authorName) ? "Organization" : "Person", name: a.authorName }, publisher,
        datePublished: a.publishedAt, dateModified: a.updatedAt, inLanguage: lang, mainEntityOfPage: a.canonicalUrl ?? url,
        articleSection: category, ...(a.tags.length ? { keywords: a.tags.join(", ") } : {}) };
  const { "@context": context, ...breadcrumb } = breadcrumbLd([...crumbs, [a.title, `/${lang}/blog/${slug}`]]);
  const share = [
    ["WhatsApp", `https://wa.me/?text=${encodeURIComponent(`${a.title} ${url}`)}`],
    ["Facebook", `https://www.facebook.com/sharer/sharer.php?u=${encodeURIComponent(url)}`],
    ["LinkedIn", `https://www.linkedin.com/sharing/share-offsite/?url=${encodeURIComponent(url)}`],
    ["X", `https://twitter.com/intent/tweet?text=${encodeURIComponent(a.title)}&url=${encodeURIComponent(url)}`],
    ["Email", `mailto:?subject=${encodeURIComponent(a.title)}&body=${encodeURIComponent(url)}`],
  ];
  const crumb = "inline-flex min-h-6 min-w-6 items-center hover:text-navy";
  return (
    <>
      <script {...jsonLd({ "@context": context, "@graph": [main, breadcrumb] })} />
      <article>
        <header className="mx-auto max-w-6xl px-4 pt-8 sm:px-6 lg:pt-12">
          <nav aria-label={s.detail.breadcrumb} className="text-xs text-muted">
            {/* one line, long titles cut: no second line that moves the page when the web font arrives */}
            <ol className="flex items-center gap-1.5 whitespace-nowrap">
              {crumbs.map(([label, href]) => <li key={href} className="flex shrink-0 items-center gap-1.5"><Link href={href} className={crumb}>{label}</Link><span aria-hidden>/</span></li>)}
              <li aria-current="page" className="min-w-0 truncate text-navy">{a.title}</li>
            </ol>
          </nav>
          <div className="mt-8"><Eyebrow>{category}</Eyebrow></div>
          <h1 className="font-display mt-4 max-w-4xl text-4xl font-semibold leading-[1.1] text-balance sm:text-5xl lg:text-6xl">{a.title}</h1>
          {a.excerpt && <p className="mt-5 max-w-3xl text-lg leading-relaxed text-muted sm:text-xl">{a.excerpt}</p>}
          <p className="mt-6 flex flex-wrap items-center gap-x-3 gap-y-1 border-t border-navy/10 pt-4 text-sm text-muted">
            <span>{x.by} <span className="font-semibold text-navy">{a.authorName}</span></span><span aria-hidden>·</span>
            <time dateTime={a.publishedAt}>{fmtDate(a.publishedAt, lang)}</time>
            {updated && <><span aria-hidden>·</span><span>{x.updated} <time dateTime={a.updatedAt}>{fmtDate(a.updatedAt, lang)}</time></span></>}
            {a.kind !== "video" && <><span aria-hidden>·</span><span>{x.minutes.replace("{n}", String(readingMinutes(d.body)))}</span></>}
          </p>
        </header>
        {a.coverImage && a.kind !== "video" && (
          <figure className="mx-auto mt-8 max-w-6xl sm:px-6">
            <div className="relative aspect-[16/9] overflow-hidden bg-sand lg:aspect-[2/1]">
              <Image src={a.coverImage} alt={a.coverAlt ?? a.title} fill preload sizes="(min-width:1152px) 1104px, 100vw" className="object-cover" />
            </div>
          </figure>
        )}
        <div className="mx-auto grid max-w-6xl gap-x-16 px-4 pb-16 sm:px-6 lg:grid-cols-[minmax(0,1fr)_16rem]">
          <div className="min-w-0 max-w-[44rem]">
            {a.kind === "video" && a.youtubeId && <div className="mt-8"><LiteYouTube id={a.youtubeId} title={a.title} labels={{ play: x.play, note: x.videoNote }} /></div>}
            {d.videoDescription && <p className="mt-4 whitespace-pre-line text-muted">{d.videoDescription}</p>}
            {toc.length > 2 && (
              <details className="mt-8 border border-navy/10 bg-white px-5 py-3 lg:hidden">
                <summary className="min-h-8 cursor-pointer content-center font-semibold">{x.toc}</summary>
                <ol className="mt-2 text-sm">{toc.map((h) => <li key={h.id}><a href={`#${h.id}`} className="block py-2 text-muted hover:text-navy">{h.text}</a></li>)}</ol>
              </details>
            )}
            <div data-testid="article-body" className="mt-6 text-lg leading-[1.75] text-navy/90 [overflow-wrap:anywhere]"><ArticleText text={d.body} lang={lang} /></div>
            {a.tags.length > 0 && (
              <div className="mt-12 flex flex-wrap items-center gap-2">
                <span className="mr-2 text-sm font-semibold">{x.tags}</span>
                {a.tags.map((t) => <Link key={t} rel="nofollow" href={`/${lang}/blog?tag=${encodeURIComponent(t)}`} className="inline-flex min-h-9 items-center bg-sand px-3 text-sm hover:bg-gold-100">{t}</Link>)}
              </div>
            )}
            <div className="mt-8 flex flex-wrap items-center gap-2 border-t border-navy/10 pt-6">
              <span className="mr-2 text-sm font-semibold">{x.share}</span>
              {share.map(([n, href]) => <a key={n} href={href} target="_blank" rel="noopener noreferrer" className="inline-flex min-h-10 items-center border border-navy/20 px-3 text-sm hover:border-navy">{n}</a>)}
              <CopyLink url={url} labels={{ copy: x.copy, copied: x.copied }} />
            </div>
          </div>
          <aside className="mt-12">
            <div className="lg:sticky lg:top-28">
              {toc.length > 2 && (
                <nav aria-label={x.toc} className="mb-10 hidden lg:block">
                  <p className="text-sm font-semibold">{x.toc}</p>
                  <ol className="mt-3 border-l border-navy/15 text-sm">{toc.map((h) => <li key={h.id}><a href={`#${h.id}`} className="block py-1.5 pl-4 leading-snug text-muted hover:text-navy">{h.text}</a></li>)}</ol>
                </nav>
              )}
              <nav aria-label={x.explore.title} data-testid="article-explore">
                <p className="text-sm font-semibold">{x.explore.title}</p>
                <ul className="mt-2 divide-y divide-navy/10 border-y border-navy/10">
                  {explore.map(([href, label]) => <li key={href}><Link href={`/${lang}${href}`} className="group flex min-h-12 items-center justify-between gap-3 text-sm hover:text-gold-700">{label}<Arrow className="size-4 shrink-0 text-gold-700 transition-transform group-hover:translate-x-1" /></Link></li>)}
                </ul>
              </nav>
            </div>
          </aside>
        </div>
      </article>
      {d.related.length > 0 && (
        <section aria-labelledby="related-articles" className="border-t border-navy/10 bg-sand/40">
          <div className="mx-auto max-w-7xl px-4 py-14 sm:px-6 lg:px-8">
            <h2 id="related-articles" className="font-display text-3xl font-semibold">{x.related}</h2>
            <ul className="mt-8 grid gap-6 sm:grid-cols-2 lg:grid-cols-3">{d.related.map((r) => <ArticleCard key={r.id} a={r} lang={lang} x={extra} />)}</ul>
          </div>
        </section>
      )}
    </>
  );
}
