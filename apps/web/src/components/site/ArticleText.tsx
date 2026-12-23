// Shared by the public article page and the staff preview.
import Link from "next/link";
import { parseBlocks, parseInline } from "@/lib/articleText";

function Inline({ text, lang }: { text: string; lang: string }) {
  return parseInline(text).map((i, k) => {
    if (i.type === "text") return i.text;
    if (i.type === "bold") return <strong key={k} className="font-semibold text-navy">{i.text}</strong>;
    const cls = "font-medium text-navy underline decoration-gold-600 decoration-2 underline-offset-4 hover:decoration-navy";
    // "/properties" means this language's page; "/hi/…" is kept as typed.
    if (i.href.startsWith("/")) return <Link key={k} href={/^\/(en|hi)(\/|$)/.test(i.href) ? i.href : `/${lang}${i.href}`} className={cls}>{i.text}</Link>;
    return <a key={k} href={i.href} className={cls} {...(i.href.startsWith("https:") ? { target: "_blank", rel: "noopener noreferrer" } : {})}>{i.text}</a>;
  });
}

/** Article body from the plain-text format described in lib/articleText.ts. No HTML is ever rendered. */
export function ArticleText({ text, lang }: { text: string; lang: string }) {
  return parseBlocks(text).map((b, k) => {
    switch (b.type) {
      case "h2": return <h2 key={k} id={b.id} className="font-display mt-12 text-3xl font-semibold leading-tight sm:text-[2.125rem]"><Inline text={b.text} lang={lang} /></h2>;
      case "h3": return <h3 key={k} className="font-display mt-9 text-2xl font-semibold leading-snug"><Inline text={b.text} lang={lang} /></h3>;
      case "quote": return <blockquote key={k} className="font-display mt-8 whitespace-pre-line border-l-2 border-gold-600 pl-6 text-2xl italic leading-snug"><Inline text={b.text} lang={lang} /></blockquote>;
      case "ul": return <ul key={k} className="mt-5 list-disc space-y-2 pl-6 marker:text-gold-700">{b.items.map((l, j) => <li key={j}><Inline text={l} lang={lang} /></li>)}</ul>;
      case "ol": return <ol key={k} className="mt-5 list-decimal space-y-2 pl-6 marker:font-semibold marker:text-gold-700">{b.items.map((l, j) => <li key={j}><Inline text={l} lang={lang} /></li>)}</ol>;
      default: return <p key={k} className="mt-5 whitespace-pre-line"><Inline text={"text" in b ? b.text : ""} lang={lang} /></p>;
    }
  });
}
