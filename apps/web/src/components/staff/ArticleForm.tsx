"use client";

import { cloneElement, startTransition, useActionState, useId, useState, type ReactElement } from "react";
import type { BlogStaffDictionary } from "@/i18n/blogStaff";
import { slugify } from "@/lib/blog";
import type { ArticleFull } from "@/lib/staff";

type Labels = { title: string; slug: string; excerpt: string; body: string; english: string; hindi: string; kind: string; category: string; author: string; youtube: string;
  save: string; videoDescription: string; articles: string; videos: string };
export type ArticleFormState = { error: string | null };

const field = "mt-1 block min-h-11 w-full rounded-lg border border-slate/40 bg-white px-3 py-2";

/** Label, control and help text; the help is the control's description, not part of its name. `length` shows a counter. */
function Field({ label, help, length, children }: { label: string; help?: string; length?: [number, number]; children: ReactElement<{ "aria-describedby"?: string }> }) {
  const id = useId();
  return (
    <div className="text-sm">
      {length && <span aria-hidden className={`float-right text-xs tabular-nums ${length[0] > length[1] ? "font-semibold text-red-800" : "text-slate"}`}>{length[0]}/{length[1]}</span>}
      <label className="block"><span className="font-medium">{label}</span>{help ? cloneElement(children, { "aria-describedby": id }) : children}</label>
      {help && <p id={id} className="mt-1 text-xs text-slate">{help}</p>}
    </div>
  );
}

/** One language of the article: text, tags, and how it looks in search results. */
function LanguageFields({ p, legend, a, t, l, site }: { p: "en" | "hi"; legend: string; a: ArticleFull | null; t: BlogStaffDictionary; l: Labels; site: string }) {
  const v = a?.[p];
  const required = p === "en";
  const [title, setTitle] = useState(v?.title ?? "");
  const [slug, setSlug] = useState(v?.slug ?? "");
  const [ownSlug, setOwnSlug] = useState(!!v?.slug);   // once typed (or saved) the slug no longer follows the title
  const [excerpt, setExcerpt] = useState(v?.excerpt ?? "");
  const [seoTitle, setSeoTitle] = useState(v?.seoTitle ?? "");
  const [meta, setMeta] = useState(v?.metaDescription ?? "");
  return (
    <fieldset lang={p} className="grid gap-4 rounded-xl border border-slate/20 bg-white p-4">
      <legend className="px-1 font-semibold">{legend}</legend>
      <Field label={l.title}><input name={`${p}Title`} value={title} required={required} maxLength={200} className={field}
        onChange={(e) => { setTitle(e.target.value); if (!ownSlug) setSlug(slugify(e.target.value)); }} /></Field>
      <Field label={l.slug} help={t.slugHelp}><input name={`${p}Slug`} value={slug} required={required || title !== ""} pattern="[a-z0-9]+(-[a-z0-9]+)*" maxLength={200} className={field}
        onChange={(e) => { setOwnSlug(e.target.value !== ""); setSlug(e.target.value); }} /></Field>
      <Field label={l.excerpt} help={t.summaryHelp}><textarea name={`${p}Excerpt`} value={excerpt} onChange={(e) => setExcerpt(e.target.value)} maxLength={400} rows={2} className={field} /></Field>
      <Field label={l.body} help={t.bodyHelp}><textarea name={`${p}Body`} defaultValue={v?.body ?? ""} required={required || title !== ""} maxLength={50000} rows={18} className={`${field} leading-relaxed`} /></Field>
      <div className="grid gap-4 sm:grid-cols-2">
        <Field label={t.tags} help={t.tagsHelp}><input name={`${p}Tags`} defaultValue={v?.tags.join(", ") ?? ""} maxLength={420} className={field} /></Field>
        <Field label={t.coverAlt} help={t.coverAltHelp}><input name={`${p}CoverAlt`} defaultValue={v?.coverAlt ?? ""} maxLength={250} className={field} /></Field>
      </div>
      <details className="rounded-lg border border-slate/20 p-3" open={!!(v?.seoTitle || v?.metaDescription || v?.canonicalUrl)}>
        <summary className="min-h-8 cursor-pointer content-center font-semibold">{t.seo}</summary>
        <div className="mt-3 grid gap-4">
          <Field label={t.seoTitle} help={t.seoTitleHelp} length={[seoTitle.length, 60]}><input name={`${p}SeoTitle`} value={seoTitle} onChange={(e) => setSeoTitle(e.target.value)} maxLength={120} className={field} /></Field>
          <Field label={t.meta} help={t.metaHelp} length={[meta.length, 155]}><textarea name={`${p}MetaDescription`} value={meta} onChange={(e) => setMeta(e.target.value)} maxLength={320} rows={2} className={field} /></Field>
          <Field label={t.canonical} help={t.canonicalHelp}><input name={`${p}CanonicalUrl`} type="url" pattern="https://.+" defaultValue={v?.canonicalUrl ?? ""} maxLength={500} className={field} /></Field>
          <div className="rounded-lg bg-ivory p-3">
            <p className="text-xs text-slate">{t.preview}</p>
            <p className="mt-1 truncate text-xs">{site}/{p}/blog/{slug || "…"}</p>
            <p className="truncate text-lg text-[#1a0dab]">{seoTitle || title || "…"}</p>
            <p className="line-clamp-2 text-sm text-slate">{meta || excerpt || "…"}</p>
          </div>
        </div>
      </details>
    </fieldset>
  );
}

/** Blog article editor. A failed save keeps everything that was typed (the form is never reset or reloaded). */
export function ArticleForm({ lang, a, t, l, site, categories, covers, canFeature, errors, action }: {
  lang: string; a: ArticleFull | null; t: BlogStaffDictionary; l: Labels; site: string; categories: { code: string; label: string }[];
  covers: { id: string; label: string }[]; canFeature: boolean; errors: Record<string, string>;
  action: (prev: ArticleFormState, f: FormData) => Promise<ArticleFormState>;
}) {
  const [state, submit, pending] = useActionState(action, { error: null });
  const [kind, setKind] = useState(a?.kind ?? "article");
  const [dirty, setDirty] = useState(false);   // the page hides the publishing controls while there are unsaved changes
  return (
    <form data-testid="article-form" data-dirty={dirty} className="grid gap-4" onInput={() => setDirty(true)}
      onSubmit={(e) => { e.preventDefault(); const f = new FormData(e.currentTarget); startTransition(() => submit(f)); }}>
      <input type="hidden" name="lang" value={lang} />
      {a && <input type="hidden" name="id" value={a.id} />}
      <fieldset className="grid gap-4 rounded-xl border border-slate/20 bg-white p-4 sm:grid-cols-2" data-testid="article-details">
        <legend className="px-1 font-semibold">{t.details}</legend>
        <Field label={l.category}><select name="category" defaultValue={a?.category ?? categories[0].code} className={field}>{categories.map((c) => <option key={c.code} value={c.code}>{c.label}</option>)}</select></Field>
        <Field label={l.author}><input name="authorName" defaultValue={a?.authorName ?? ""} required maxLength={120} className={field} /></Field>
        <Field label={t.image} help={t.imageHelp}>
          <select name="coverMediaId" defaultValue={a?.coverMediaId ?? ""} className={field}><option value="">{t.noImage}</option>{covers.map((m) => <option key={m.id} value={m.id}>{m.label}</option>)}</select>
        </Field>
        <Field label={l.kind}><select name="kind" value={kind} onChange={(e) => setKind(e.target.value)} className={field}><option value="article">{l.articles}</option><option value="video">{l.videos}</option></select></Field>
        {kind === "video" && <>
          <Field label={l.youtube}><input name="youtubeId" defaultValue={a?.youtubeId ?? ""} required pattern="[A-Za-z0-9_\-]{11}" maxLength={11} className={field} /></Field>
          <Field label={l.videoDescription}><textarea name="videoDescription" defaultValue={a?.videoDescription ?? ""} maxLength={2000} rows={2} className={field} /></Field>
        </>}
        {canFeature && <label className="flex min-h-11 items-center gap-2 text-sm sm:col-span-2"><input type="checkbox" name="featured" defaultChecked={a?.featured} className="size-5" />{t.featured}</label>}
      </fieldset>
      <LanguageFields p="en" legend={l.english} a={a} t={t} l={l} site={site} />
      <LanguageFields p="hi" legend={l.hindi} a={a} t={t} l={l} site={site} />
      {state.error && !pending && <p role="alert" data-testid="form-error" className="rounded-lg bg-red-50 p-3 text-sm font-medium text-red-800">{errors[state.error] ?? errors.generic} {t.failed}</p>}
      <button disabled={pending} className="min-h-11 justify-self-start rounded-lg bg-navy px-6 font-semibold text-ivory disabled:opacity-60">{pending ? t.saving : l.save}</button>
    </form>
  );
}
