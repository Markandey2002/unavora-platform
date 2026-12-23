import type { Metadata } from "next";
import { notFound } from "next/navigation";
import { BlogList, blogListMeta, type BlogSearch } from "@/components/site/BlogList";
import { isLang } from "@/i18n/dictionaries";
import { categoryBySlug } from "@/lib/blog";

type Props = { params: Promise<{ lang: string; category: string }>; searchParams: Promise<BlogSearch> };

export async function generateMetadata({ params, searchParams }: Props): Promise<Metadata> {
  const { lang, category } = await params;
  const c = categoryBySlug(category);
  return isLang(lang) && c ? blogListMeta(lang, c.code, await searchParams) : {};
}

/** One address per category (e.g. /en/blog/category/noida), so each topic can be found and linked on its own. */
export default async function BlogCategoryPage({ params, searchParams }: Props) {
  const { lang, category } = await params;
  const c = categoryBySlug(category);
  if (!isLang(lang) || !c) notFound();
  return <BlogList lang={lang} category={c.code} searchParams={await searchParams} />;
}
