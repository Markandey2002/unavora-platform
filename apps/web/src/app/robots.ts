import type { MetadataRoute } from "next";
import { robotsFor } from "@/lib/robots";
import { siteUrl } from "@/lib/seo";

// Decided per request from the running site's own address. A prerendered robots.txt would freeze the values of the
// image build, where the server's settings do not exist (that is how "Disallow: /" reached production).
export const dynamic = "force-dynamic";

export default function robots(): MetadataRoute.Robots {
  return robotsFor(siteUrl());
}
