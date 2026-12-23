import type { Metadata } from "next";
import { notFound } from "next/navigation";
import { BlogList, blogListMeta, type BlogSearch } from "@/components/site/BlogList";
import { isLang } from "@/i18n/dictionaries";

type Props = { params: Promise<{ lang: string }>; searchParams: Promise<BlogSearch> };

export async function generateMetadata({ params, searchParams }: Props): Promise<Metadata> {
  const { lang } = await params;
  return isLang(lang) ? blogListMeta(lang, undefined, await searchParams) : {};
}

export default async function BlogPage({ params, searchParams }: Props) {
  const { lang } = await params;
  if (!isLang(lang)) notFound();
  return <BlogList lang={lang} searchParams={await searchParams} />;
}
