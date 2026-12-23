import type { Metadata } from "next";
import { cookies } from "next/headers";
import Link from "next/link";
import { notFound, redirect } from "next/navigation";
import { btn } from "@/components/site/ui";
import { getDictionary, isLang } from "@/i18n/dictionaries";
import { getExtraDictionary } from "@/i18n/extra";
import { currentCustomer, customerAuthMode } from "@/lib/customer";

export const dynamic = "force-dynamic";
export const metadata: Metadata = { title: "Customer login", robots: { index: false } };

/**
 * Customer sign-in / registration. Methods shown depend on CUSTOMER_AUTH_MODE; while it is "disabled" the page says so
 * and points to the enquiry form instead of offering a button that cannot work. E-mail one-time codes are added here
 * in a later phase. Staff never sign in here.
 */
export default async function CustomerLoginPage({
  params, searchParams,
}: { params: Promise<{ lang: string }>; searchParams: Promise<Record<string, string | undefined>> }) {
  const { lang } = await params;
  if (!isLang(lang)) notFound();
  if (await currentCustomer(await cookies())) redirect(`/${lang}/account`);
  const sp = await searchParams;
  const t = getDictionary(lang);
  const c = getExtraDictionary(lang).account.choice;
  const mode = customerAuthMode();

  return (
    <section className="mx-auto max-w-md bg-white p-6 shadow-[var(--shadow-card)] sm:p-8">
      <h1 className="font-display text-3xl font-semibold">{t.signInTitle}</h1>
      <p className="mt-2 text-muted">{t.signInSub}</p>
      {mode === "disabled" ? (
        <>
          <p role="status" className="mt-6 border-l-2 border-gold pl-4">{c.notOpen}</p>
          <Link href={`/${lang}/contact`} className={`${btn.navy} mt-6 w-full`}>{c.enquire}</Link>
        </>
      ) : (
        <>
          {sp.error && <p role="alert" className="mt-4 text-sm font-medium text-red-700">{sp.error === "unavailable" ? t.authUnavailable : t.authError}</p>}
          <a href={`/_bff/auth/google/start?lang=${lang}`}
            className="mt-6 flex min-h-12 items-center justify-center gap-3 rounded-lg border border-slate/40 bg-white px-6 font-semibold hover:bg-ivory">
            <span aria-hidden className="text-lg font-bold">G</span>{t.continueGoogle}
          </a>
          {mode === "mock" && <p className="mt-4 text-xs text-muted">{t.mockNotice}</p>}
        </>
      )}
      <Link href={`/${lang}/account`} className={`${btn.text} mt-6`}>{c.back}</Link>
    </section>
  );
}
