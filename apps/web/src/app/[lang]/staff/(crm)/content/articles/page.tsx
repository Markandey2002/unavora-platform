import type { Metadata } from "next";
import Link from "next/link";
import { notFound } from "next/navigation";
import { fmtDate } from "@/components/site/ArticleCard";
import { istInput } from "@/components/staff/Flash";
import { isLang } from "@/i18n/dictionaries";
import { getBlogStaffDictionary } from "@/i18n/blogStaff";
import { getExtraDictionary } from "@/i18n/extra";
import { getStaffDictionary } from "@/i18n/staff";
import { staffApi } from "@/lib/staff";
import { handle, isError, requireStaff } from "@/lib/staffPage";

export const metadata: Metadata = { title: "Blog" };
const STATUSES = ["draft", "in_review", "scheduled", "published", "archived"];
type Props = { params: Promise<{ lang: string }>; searchParams: Promise<Record<string, string | undefined>> };

/** All blog articles with a status filter. */
export default async function ArticlesPage({ params, searchParams }: Props) {
  const { lang } = await params;
  if (!isLang(lang)) notFound();
  const { session } = await requireStaff(lang);
  const t = getStaffDictionary(lang);
  const x = getExtraDictionary(lang);
  const b = getBlogStaffDictionary(lang);
  const rows = handle(lang, await staffApi.articles(session));
  if (isError(rows)) return <p role="alert" data-testid="not-permitted">{rows.status === 403 ? t.notPermitted : (t.errors[rows.error] ?? t.errors.generic)}</p>;
  const { status } = await searchParams;
  const active = STATUSES.find((s) => s === status);
  const shown = active ? rows.filter((a) => a.status === active) : rows;
  const tab = (on: boolean) => `inline-flex min-h-11 items-center gap-2 rounded-lg px-4 text-sm font-medium ${on ? "bg-navy text-ivory" : "bg-white hover:bg-navy/10"}`;
  return (
    <section>
      <Link href={`/${lang}/staff/content`} className="text-sm underline">← {x.staff.content}</Link>
      <div className="mt-3 flex flex-wrap items-center justify-between gap-3">
        <h1 className="text-2xl font-semibold">{x.staff.articles}</h1>
        <Link href={`/${lang}/staff/content/articles/new`} className="min-h-11 content-center rounded-lg bg-navy px-5 font-semibold text-ivory">{x.staff.newArticle}</Link>
      </div>
      <nav aria-label={x.staff.articles} className="mt-5 flex flex-wrap gap-2">
        <Link href="?" aria-current={!active ? "page" : undefined} className={tab(!active)}>{b.all} <span className="tabular-nums opacity-70">{rows.length}</span></Link>
        {STATUSES.map((s) => <Link key={s} href={`?status=${s}`} aria-current={active === s ? "page" : undefined} className={tab(active === s)}>{b.status[s]} <span className="tabular-nums opacity-70">{rows.filter((a) => a.status === s).length}</span></Link>)}
      </nav>
      {shown.length === 0 && <p className="mt-6 text-slate">{b.none}</p>}
      <ul className="mt-4 grid gap-3" data-testid="article-list">
        {shown.map((a) => (
          <li key={a.id} className="rounded-xl border border-slate/20 bg-white p-4">
            <Link href={`/${lang}/staff/content/articles/${a.id}`} className="font-semibold underline-offset-4 hover:underline">{a.titleEn}</Link>
            <span className="ml-2 rounded bg-gold/30 px-2 py-0.5 text-xs">{b.status[a.status]}</span>
            <p className="mt-1 text-sm text-slate">
              {[x.insights.categories[a.category] ?? a.category, a.authorName, a.hasHindi ? b.both : b.noHindi, a.kind === "video" && x.insights.videos,
                a.publishedAt && (a.status === "scheduled" ? `${b.goesLive} ${istInput(new Date(a.publishedAt)).replace("T", " ")} IST` : a.status === "published" && `${b.publishedOn} ${fmtDate(a.publishedAt, lang)}`)].filter(Boolean).join(" · ")}
            </p>
          </li>
        ))}
      </ul>
    </section>
  );
}
