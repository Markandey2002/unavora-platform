import type { Metadata } from "next";
import Link from "next/link";
import { notFound } from "next/navigation";
import { fmtDate } from "@/components/site/ArticleCard";
import { ArticleForm } from "@/components/staff/ArticleForm";
import { Flash, istInput } from "@/components/staff/Flash";
import { isLang } from "@/i18n/dictionaries";
import { getBlogStaffDictionary } from "@/i18n/blogStaff";
import { getExtraDictionary } from "@/i18n/extra";
import { getStaffDictionary } from "@/i18n/staff";
import { BLOG_CATEGORIES } from "@/lib/blog";
import { siteUrl } from "@/lib/seo";
import { can, staffApi, type ArticleFull } from "@/lib/staff";
import { handle, isError, requireStaff } from "@/lib/staffPage";
import { saveArticle, setArticleStatus } from "../../../content-actions";

export const metadata: Metadata = { title: "Edit article" };
type Props = { params: Promise<{ lang: string; id: string }>; searchParams: Promise<Record<string, string | undefined>> };

/** Write an article (English required, Hindi optional), then submit, publish, schedule, unpublish or archive it. */
export default async function ArticleEditor({ params, searchParams }: Props) {
  const { lang, id } = await params;
  if (!isLang(lang) || (id !== "new" && !/^[0-9a-f-]{36}$/.test(id))) notFound();
  const sp = await searchParams;
  const { session, me } = await requireStaff(lang);
  const t = getStaffDictionary(lang);
  const x = getExtraDictionary(lang);
  const b = getBlogStaffDictionary(lang);
  if (!can(me, "cms.manage")) return <p role="alert" data-testid="not-permitted">{t.notPermitted}</p>;
  let a: ArticleFull | null = null;
  if (id !== "new") {
    const r = handle(lang, await staffApi.article(session, id));
    if (isError(r)) return <p role="alert" data-testid="not-permitted">{r.status === 403 ? t.notPermitted : t.notFound}</p>;
    a = r;
  }
  const lib = await staffApi.cmsLibrary(session);
  const covers = (lib.ok ? lib.data : []).filter((m) => ["editorial", "brand", "actual_photo", "representative", "render"].includes(m.kind))
    .map((m) => ({ id: m.id, label: `${m.altEn ?? m.id.slice(0, 8)} · ${x.cms.kinds[m.kind] ?? m.kind}${m.approvedAt ? "" : ` (${b.notApproved})`}` }));
  // An article from before the blog keeps its old category until someone chooses a new one.
  const codes: string[] = BLOG_CATEGORIES.map((c) => c.code);
  if (a && !codes.includes(a.category)) codes.unshift(a.category);
  const publisher = can(me, "cms.publish");
  const hidden = a && <><input type="hidden" name="lang" value={lang} /><input type="hidden" name="id" value={a.id} /></>;
  const plain = "min-h-11 rounded-lg border border-navy px-5 font-semibold";
  return (
    <div className="group/edit space-y-4">
      <Link href={`/${lang}/staff/content/articles`} className="text-sm underline">← {x.staff.articles}</Link>
      <Flash saved={sp.saved} error={sp.error} t={t} />
      <h1 className="text-2xl font-semibold">{a ? a.en.title : x.staff.newArticle}
        {a && <span className="ml-2 rounded bg-gold/30 px-2 py-0.5 text-sm" data-testid="article-status" data-status={a.status}>{b.status[a.status]}</span>}</h1>
      {a && (
        <div className="flex flex-wrap items-center gap-x-5 gap-y-2 text-sm">
          <Link href={`/${lang}/staff/content/articles/${a.id}/preview`} className="inline-flex min-h-11 items-center rounded-lg border border-navy px-4 font-semibold" data-testid="article-preview">{x.cms.previewArticle} ↗</Link>
          {a.status === "published" && <Link href={`/en/blog/${a.en.slug}`} className="underline">/en/blog/{a.en.slug}</Link>}
          {a.status === "published" && a.hi && <Link href={`/hi/blog/${a.hi.slug}`} className="underline">/hi/blog/{a.hi.slug}</Link>}
          {a.status === "scheduled" && a.publishedAt && <span data-testid="article-time">{b.goesLive}: {istInput(new Date(a.publishedAt)).replace("T", " ")} IST</span>}
          {a.reviewedBy && a.reviewedAt && <span className="text-slate">{b.checkedBy.replace("{name}", a.reviewedBy).replace("{date}", fmtDate(a.reviewedAt, lang))}</span>}
        </div>
      )}
      {a && !a.canEdit ? <p role="status" className="rounded-lg bg-gold/20 p-3">{b.locked}</p> : (
        <ArticleForm key={`${a?.id ?? "new"}-${sp.saved ?? ""}`} lang={lang} a={a} t={b} site={siteUrl().replace(/^https?:\/\//, "")} covers={covers} canFeature={publisher} errors={t.errors} action={saveArticle}
          categories={codes.map((code) => ({ code, label: x.insights.categories[code] ?? code }))}
          l={{ title: x.staff.titleF, slug: x.staff.slug, excerpt: x.staff.excerpt, body: x.staff.body, english: x.staff.english, hindi: x.staff.hindi, kind: x.staff.kind,
            category: x.staff.category, author: x.staff.author, youtube: x.staff.youtube, save: x.staff.save, videoDescription: `${x.cms.description} (video)`, articles: x.insights.articles, videos: x.insights.videos }} />
      )}
      {a && <p role="status" data-testid="unsaved" className="hidden rounded-lg bg-gold/20 p-3 text-sm group-has-[[data-dirty=true]]/edit:block">{b.unsaved}</p>}
      {a && publisher && a.status !== "published" && (
        <form action={setArticleStatus} data-testid="article-publish" className="grid gap-4 rounded-xl border border-slate/20 bg-white p-4 group-has-[[data-dirty=true]]/edit:hidden">
          {hidden}
          <h2 className="font-semibold">{b.approve}</h2>
          <p className="text-sm text-slate">{b.factsNote}</p>
          <label className="flex items-start gap-3 text-sm"><input type="checkbox" name="factsChecked" required className="mt-0.5 size-5 shrink-0" />{b.facts}</label>
          <div className="flex flex-wrap items-end gap-3">
            <button name="status" value="published" className="min-h-11 rounded-lg bg-gold px-5 font-semibold text-navy">{x.staff.publish}</button>
            <label className="text-sm">{b.time}<input type="datetime-local" name="publishAt" defaultValue={a.status === "scheduled" && a.publishedAt ? istInput(new Date(a.publishedAt)) : undefined} className="mt-1 block min-h-11 rounded-lg border border-slate/40 px-3" /></label>
            <button name="status" value="scheduled" className={plain}>{b.schedule}</button>
          </div>
        </form>
      )}
      {a && (publisher || a.status === "draft" || a.status === "in_review") && (
        <form action={setArticleStatus} aria-label={b.other} className="flex flex-wrap gap-3 group-has-[[data-dirty=true]]/edit:hidden">
          {hidden}
          {a.status === "draft" && !publisher && <button name="status" value="in_review" className="min-h-11 rounded-lg bg-gold px-5 font-semibold text-navy">{b.submit}</button>}
          {a.status !== "draft" && <button name="status" value="draft" className={plain}>{x.staff.unpublish}</button>}
          {publisher && a.status !== "archived" && <button name="status" value="archived" className="min-h-11 rounded-lg border border-slate/40 px-5">{x.staff.archive}</button>}
        </form>
      )}
    </div>
  );
}
