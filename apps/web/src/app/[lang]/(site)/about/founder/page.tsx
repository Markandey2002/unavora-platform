import type { Metadata } from "next";
import Link from "next/link";
import { notFound } from "next/navigation";
import { FounderPortrait } from "@/components/site/FounderPortrait";
import { Arrow, btn, Eyebrow, Icon, SectionHeading } from "@/components/site/ui";
import { isLang } from "@/i18n/dictionaries";
import { FOUNDER_PATH, founderLabels, founderProfile } from "@/i18n/founder";
import { getSiteDictionary } from "@/i18n/site";
import { people } from "@/lib/assets";
import { BRAND } from "@/lib/brand";
import { jsonLd, seoMeta, siteUrl } from "@/lib/seo";

type Props = { params: Promise<{ lang: string }> };

/** Column span for the last card of an n-card grid (2 columns from sm, 4 from lg) so the final row has no gap. */
function lastSpan(n: number): string {
  const sm = n % 2 === 1 ? "sm:col-span-2" : "";
  const lg = ({ 1: "lg:col-span-4", 2: "lg:col-span-3", 3: "lg:col-span-2", 0: "lg:col-span-1" } as Record<number, string>)[n % 4];
  return `${sm} ${lg}`;
}

export async function generateMetadata({ params }: Props): Promise<Metadata> {
  const { lang } = await params;
  if (!isLang(lang)) return {};
  const l = founderLabels(lang);
  // A language without a reviewed profile is not indexed and gets no hreflang (it shows the English text).
  const reviewed = (["en", "hi"] as const).filter((k) => founderProfile[k]);
  const meta = await seoMeta(lang, FOUNDER_PATH, l.metaTitle, l.metaDescription, {
    noindex: !founderProfile[lang],
    paths: Object.fromEntries(reviewed.map((k) => [k, FOUNDER_PATH])),
  });
  // Share the real portrait once it exists; until then the brand sharing image from pageMeta stays.
  const photo = people.founder;
  return photo
    ? { ...meta, openGraph: { ...meta.openGraph, images: [{ url: photo.src, width: photo.width, height: photo.height, alt: l.portraitAlt }] } }
    : meta;
}

export default async function FounderPage({ params }: Props) {
  const { lang } = await params;
  if (!isLang(lang)) notFound();
  const s = getSiteDictionary(lang);
  const l = founderLabels(lang);
  const p = founderProfile[lang] ?? founderProfile.en;
  const contentLang = founderProfile[lang] ? lang : "en";
  const cl = founderLabels(contentLang);   // labels inside the profile text follow the text's language
  const mail = `mailto:${p.email}`;
  const ld = {
    "@context": "https://schema.org", "@type": "ProfilePage", inLanguage: contentLang,
    url: `${siteUrl()}/${lang}${FOUNDER_PATH}`,
    mainEntity: {
      "@type": "Person", name: p.name, jobTitle: "Founder & Director", email: `mailto:${p.email}`,
      worksFor: { "@type": "Organization", name: BRAND.name.en, legalName: p.legalEntity, url: siteUrl() },
      ...(people.founder ? { image: `${siteUrl()}${people.founder.src}` } : {}),
    },
  };

  return (
    <>
      <script {...jsonLd(ld)} />

      {/* Hero: portrait | name, designation, qualifications, expertise, tagline */}
      <section className="relative overflow-hidden border-b border-navy/10 bg-sand/60">
        <div className="mx-auto max-w-7xl px-4 pb-14 pt-8 sm:px-6 lg:px-8 lg:pb-20 lg:pt-12">
          <nav aria-label={s.detail.breadcrumb} className="text-xs text-muted">
            <ol className="flex flex-wrap items-center gap-1.5">
              <li><Link href={`/${lang}`} className="inline-flex min-h-6 min-w-6 items-center hover:text-navy">{s.detail.home}</Link></li>
              <li className="flex items-center gap-1.5"><span aria-hidden>/</span><Link href={`/${lang}/about`} className="inline-flex min-h-6 min-w-6 items-center hover:text-navy">{s.nav.about}</Link></li>
              <li className="flex items-center gap-1.5"><span aria-hidden>/</span><span aria-current="page" className="text-navy">{l.nav}</span></li>
            </ol>
          </nav>

          {!founderProfile[lang] && (
            <p role="note" data-testid="translation-pending" className="mt-5 max-w-3xl border-l-2 border-gold-600 bg-ivory px-4 py-3 text-sm leading-relaxed text-navy">
              {l.translationPending}
            </p>
          )}

          <div className="mt-8 grid items-center gap-12 sm:mt-10 lg:grid-cols-[minmax(0,5fr)_minmax(0,7fr)] lg:gap-16 xl:gap-24">
            <FounderPortrait photo={people.founder} lang={lang} alt={l.portraitAlt} pendingText={l.portraitPending} pendingLabel={l.portraitPendingLabel} priority />

            <div lang={contentLang} className="min-w-0">
              <h1>
                <span className="eyebrow flex items-center gap-3 text-gold-700" lang={lang}>
                  <span aria-hidden className="h-px w-8 bg-current" />{l.pageTitle}
                </span>
                <span className="font-display mt-4 block text-5xl font-semibold uppercase leading-[1.02] tracking-[0.02em] text-navy sm:text-6xl xl:text-7xl">{p.name}</span>
              </h1>
              <p className="mt-5 text-base font-semibold uppercase tracking-[0.12em] text-navy sm:text-lg">{p.designation}</p>
              <p className="mt-1.5 text-sm uppercase tracking-[0.12em] text-muted">{p.legalEntity}</p>

              <span aria-hidden className="mt-7 block h-px w-20 bg-gold-600" />

              <h2 className="sr-only" lang={lang}>{l.qualificationsLabel}</h2>
              <ul className="mt-7 space-y-2.5">
                {p.qualifications.map((q) => (
                  <li key={q} className="flex gap-3 text-[0.95rem] leading-snug text-navy sm:text-base">
                    <Icon name="check" className="mt-0.5 size-5 shrink-0 text-gold-700" />{q}
                  </li>
                ))}
              </ul>

              <h2 className="sr-only" lang={lang}>{l.expertiseLabel}</h2>
              <ul className="mt-6 flex flex-wrap gap-2">
                {p.expertise.map((e) => (
                  <li key={e} className="border border-navy/15 bg-ivory px-3 py-1.5 text-xs font-semibold uppercase tracking-[0.12em] text-navy">{e}</li>
                ))}
              </ul>

              <p className="font-display mt-8 text-xl italic leading-snug text-gold-700 sm:text-2xl">{p.tagline}</p>

              <div className="mt-8 flex flex-col gap-3 sm:flex-row sm:flex-wrap" lang={lang}>
                <a href={mail} className={btn.navy}><Icon name="mail" className="size-4" />{l.emailCta}</a>
                <a href="#founder-message" className={btn.outline}>{l.readMessage}<Arrow /></a>
              </div>
            </div>
          </div>
        </div>
      </section>

      <div lang={contentLang}>
        {/* Biography */}
        <section aria-labelledby="founder-bio" className="bg-white">
          <div className="mx-auto grid max-w-7xl gap-10 px-4 py-16 sm:px-6 lg:grid-cols-[minmax(0,4fr)_minmax(0,8fr)] lg:gap-16 lg:px-8 lg:py-24">
            <div>
              <Eyebrow>{p.name}</Eyebrow>
              <h2 id="founder-bio" className="font-display mt-4 text-3xl font-semibold leading-[1.1] sm:text-4xl lg:text-[2.75rem]">{p.bio.title}</h2>
            </div>
            <div className="max-w-[68ch] space-y-6">
              <p className="font-display text-xl leading-relaxed text-navy sm:text-2xl sm:leading-snug">{p.bio.paragraphs[0]}</p>
              {p.bio.paragraphs.slice(1).map((t) => <p key={t} className="text-base leading-relaxed text-muted sm:text-lg">{t}</p>)}
            </div>
          </div>
        </section>

        {/* Qualifications */}
        <section aria-labelledby="founder-academic" className="bg-navy text-ivory">
          <div className="mx-auto max-w-7xl px-4 py-16 sm:px-6 lg:px-8 lg:py-24">
            <SectionHeading id="founder-academic" light eyebrow={cl.qualificationsLabel} title={p.academic.title} />
            <ul className="mt-12 grid gap-6 md:grid-cols-2">
              {p.academic.cards.map((c, i) => (
                <li key={c.title} className="relative flex flex-col border border-ivory/15 bg-navy-800 p-7 sm:p-9">
                  <span aria-hidden className="absolute left-0 top-0 h-1 w-16 bg-gold" />
                  <span aria-hidden className="font-display text-sm font-semibold text-gold">0{i + 1}</span>
                  <h3 className="font-display mt-3 text-2xl font-semibold leading-snug sm:text-[1.7rem]">{c.title}</h3>
                  <p className="mt-2 text-sm font-semibold uppercase tracking-[0.1em] text-gold">{c.detail}</p>
                  <p className="mt-5 text-base leading-relaxed text-ivory/75">{c.body}</p>
                </li>
              ))}
            </ul>
            <p className="font-display mt-10 max-w-3xl text-xl leading-snug text-ivory/90 sm:text-2xl">{p.academic.closing}</p>
          </div>
        </section>

        {/* Banking & wealth management */}
        <section aria-labelledby="founder-banking" className="mx-auto max-w-7xl px-4 py-16 sm:px-6 lg:px-8 lg:py-24">
          <div className="grid gap-10 lg:grid-cols-2 lg:gap-16">
            <div>
              <Eyebrow>{cl.expertiseLabel}</Eyebrow>
              <h2 id="founder-banking" className="font-display mt-4 text-3xl font-semibold leading-[1.1] sm:text-4xl lg:text-[2.75rem]">{p.banking.title}</h2>
              <div className="mt-8 max-w-[68ch] space-y-5">
                {p.banking.paragraphs.map((t) => <p key={t} className="text-base leading-relaxed text-muted sm:text-lg">{t}</p>)}
              </div>
            </div>
            <div className="self-start bg-white p-7 shadow-[var(--shadow-card)] sm:p-9">
              <h3 className="eyebrow text-gold-700">{p.banking.areasLabel}</h3>
              <ul className="mt-5 divide-y divide-navy/10">
                {p.banking.areas.map((a) => (
                  <li key={a} className="flex items-center gap-4 py-3.5 text-base text-navy">
                    <span aria-hidden className="size-1.5 shrink-0 rotate-45 bg-gold-600" />{a}
                  </li>
                ))}
              </ul>
            </div>
          </div>
        </section>

        {/* Real estate expertise & vision */}
        <section aria-labelledby="founder-realestate" className="border-y border-navy/10 bg-sand/60">
          <div className="mx-auto max-w-7xl px-4 py-16 sm:px-6 lg:px-8 lg:py-24">
            <div className="grid gap-8 lg:grid-cols-2 lg:gap-16">
              <h2 id="founder-realestate" className="font-display text-3xl font-semibold leading-[1.1] sm:text-4xl lg:text-[2.75rem]">{p.realEstate.title}</h2>
              <div className="max-w-[68ch] space-y-5">
                <p className="font-display text-xl leading-snug text-navy sm:text-2xl">{p.realEstate.lead}</p>
                <p className="text-base leading-relaxed text-muted sm:text-lg">{p.realEstate.focusIntro}</p>
              </div>
            </div>
            <h3 className="eyebrow mt-12 text-gold-700">{p.realEstate.focusLabel}</h3>
            <ul className="mt-5 grid gap-px bg-navy/10 sm:grid-cols-2 lg:grid-cols-4">
              {p.realEstate.focus.map((f, i, all) => (
                // the last card stretches to close the row (no empty cell in the 2- and 4-column grids)
                <li key={f} className={`bg-ivory p-6 ${i === all.length - 1 ? lastSpan(all.length) : ""}`}>
                  <span aria-hidden className="font-display text-sm font-semibold text-gold-700">0{i + 1}</span>
                  <p className="mt-2 text-base font-semibold leading-snug text-navy">{f}</p>
                </li>
              ))}
            </ul>
            <div className="mt-12 flex flex-col gap-6 border-t border-navy/10 pt-10 lg:flex-row lg:items-center lg:justify-between">
              <p className="max-w-2xl text-lg leading-relaxed text-navy">{p.realEstate.vision}</p>
              <ul className="flex flex-wrap gap-2">
                {p.realEstate.cities.map((c) => (
                  <li key={c} className="inline-flex min-h-10 items-center gap-2 border border-navy/15 bg-white px-4 text-sm font-medium text-navy">
                    <Icon name="pin" className="size-4 text-gold-700" />{c}
                  </li>
                ))}
              </ul>
            </div>
          </div>
        </section>

        {/* Founder's message */}
        <section id="founder-message" aria-labelledby="founder-message-title" className="bg-gold-100">
          <div className="mx-auto max-w-5xl px-4 py-16 sm:px-6 lg:px-8 lg:py-24">
            <h2 id="founder-message-title" className="eyebrow flex items-center gap-3 text-gold-700">
              <span aria-hidden className="h-px w-8 bg-current" />{p.message.title}
            </h2>
            <figure className="relative mt-8">
              <span aria-hidden className="font-display pointer-events-none absolute -left-1 -top-10 select-none text-[7rem] leading-none text-gold-600/50 sm:-left-8 sm:-top-14 sm:text-[10rem]">“</span>
              <blockquote className="relative space-y-6">
                {p.message.paragraphs.map((t) => (
                  <p key={t} className="font-display text-2xl leading-snug text-navy sm:text-3xl lg:text-[2.1rem] lg:leading-[1.3]">{t}</p>
                ))}
              </blockquote>
              <figcaption className="mt-10 flex items-center gap-5">
                <span aria-hidden className="h-px w-12 bg-gold-700" />
                <span>
                  <span className="font-display block text-2xl font-semibold uppercase tracking-[0.06em] text-navy">{p.message.signName}</span>
                  <span className="mt-1 block text-sm font-semibold uppercase tracking-[0.12em] text-gold-700">{p.message.signRole}</span>
                  <span className="block text-sm uppercase tracking-[0.12em] text-muted">{p.message.signCompany}</span>
                </span>
              </figcaption>
            </figure>
          </div>
        </section>
      </div>

      {/* Contact */}
      <section aria-labelledby="founder-contact" className="bg-navy text-ivory">
        <div className="mx-auto flex max-w-7xl flex-col gap-8 px-4 py-14 sm:px-6 lg:flex-row lg:items-center lg:justify-between lg:px-8 lg:py-16">
          <div className="max-w-2xl">
            <h2 id="founder-contact" className="font-display text-3xl font-semibold leading-tight sm:text-4xl">{l.contactTitle}</h2>
            <p className="mt-3 text-base leading-relaxed text-ivory/75">{l.contactBody}</p>
            <a href={mail} className="mt-5 inline-flex min-h-11 items-center gap-2 break-all text-lg font-semibold text-gold underline-offset-4 hover:underline" data-testid="founder-email">
              <Icon name="mail" className="size-5 shrink-0" /><span lang="en">{p.email}</span>
            </a>
          </div>
          <div className="flex flex-col gap-3 sm:flex-row">
            <a href={mail} className={btn.gold}>{l.emailCta}</a>
            <Link href={`/${lang}/contact`} className={btn.outlineLight}>{l.contactPage}<Arrow /></Link>
          </div>
        </div>
      </section>
    </>
  );
}
