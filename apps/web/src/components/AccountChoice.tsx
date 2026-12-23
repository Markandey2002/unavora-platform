import Link from "next/link";
import { btn } from "@/components/site/ui";
import { getExtraDictionary } from "@/i18n/extra";

/**
 * Signed-out "My account": customers and staff take separate paths from here. The staff link starts the OIDC flow
 * directly (a plain <a>: it is a redirect to the identity provider and must never be prefetched). There is
 * deliberately no staff registration link: staff accounts are created by invitation only.
 */
export function AccountChoice({ lang }: { lang: "en" | "hi" }) {
  const c = getExtraDictionary(lang).account.choice;
  const card = "flex flex-col bg-white p-6 shadow-[var(--shadow-card)] sm:p-8";
  return (
    <div className="mx-auto max-w-4xl">
      <h1 className="font-display text-3xl font-semibold sm:text-4xl">{c.title}</h1>
      <p className="mt-2 text-muted">{c.sub}</p>
      <div className="mt-8 grid gap-6 md:grid-cols-2">
        <section aria-labelledby="customer-access" className={card}>
          <h2 id="customer-access" className="font-display text-2xl font-semibold">{c.customerTitle}</h2>
          <p className="mb-6 mt-2 text-muted">{c.customerText}</p>
          <Link href={`/${lang}/account/login`} className={`${btn.navy} mt-auto w-full py-3 text-center`}>{c.customerButton}</Link>
        </section>
        <section aria-labelledby="staff-access" className={card}>
          <h2 id="staff-access" className="font-display text-2xl font-semibold">{c.staffTitle}</h2>
          <p className="mb-6 mt-2 text-muted">{c.staffText}</p>
          <a href={`/_bff/staff/login?lang=${lang}`} className={`${btn.outline} mt-auto w-full py-3 text-center`}>{c.staffButton}</a>
        </section>
      </div>
    </div>
  );
}
