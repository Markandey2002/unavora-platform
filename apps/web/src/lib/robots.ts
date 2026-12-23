import type { MetadataRoute } from "next";

/** The one public website that search engines may index. Every other address (local, test, staging) stays blocked. */
export const PRODUCTION_ORIGIN = "https://uainfrarealestate.com";

/**
 * Never crawled: BFF/auth handlers, API paths, the staff CRM and customer accounts. This only guides crawlers;
 * access is protected by the sign-in checks of those routes, not by robots.txt.
 */
export const PRIVATE_PATHS = ["/_bff/", "/api/", "/en/staff", "/hi/staff", "/en/account", "/hi/account"];

export function robotsFor(siteUrl: string): MetadataRoute.Robots {
  if (new URL(siteUrl).origin !== PRODUCTION_ORIGIN) return { rules: [{ userAgent: "*", disallow: "/" }] };
  return {
    rules: [{ userAgent: "*", allow: "/", disallow: PRIVATE_PATHS }],
    sitemap: `${PRODUCTION_ORIGIN}/sitemap.xml`,
  };
}
