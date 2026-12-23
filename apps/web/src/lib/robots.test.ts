import { describe, expect, it } from "vitest";
import { PRIVATE_PATHS, robotsFor } from "./robots";

const rule = (url: string) => [robotsFor(url).rules].flat()[0];

describe("robots.txt", () => {
  it("opens the production website and names its sitemap", () => {
    expect(rule("https://uainfrarealestate.com")).toEqual({ userAgent: "*", allow: "/", disallow: PRIVATE_PATHS });
    expect(robotsFor("https://uainfrarealestate.com").sitemap).toBe("https://uainfrarealestate.com/sitemap.xml");
  });
  it.each(["http://localhost:3000", "https://staging.uainfrarealestate.com", "http://uainfrarealestate.com", "https://uainfrarealestate.com.example.test"])(
    "blocks everything on %s", (url) => expect(robotsFor(url)).toEqual({ rules: [{ userAgent: "*", disallow: "/" }] }));
  it("blocks private routes but no public English or Hindi page", () => {
    const blocked = (path: string) => PRIVATE_PATHS.some((p) => path.startsWith(p));
    for (const l of ["en", "hi"]) {
      for (const p of ["/staff", "/staff/login", "/staff/leads", "/account", "/account/login"]) expect(blocked(`/${l}${p}`), p).toBe(true);
      for (const p of ["", "/about", "/about/founder", "/properties", "/residential", "/commercial", "/plots", "/projects", "/channel-partner",
        "/list-your-property", "/contact", "/careers", "/insights", "/blog", "/locations/noida", "/privacy", "/terms"]) expect(blocked(`/${l}${p}`), p).toBe(false);
    }
    for (const p of ["/_bff/staff/login", "/_bff/auth/google/start", "/api/v1/staff/leads"]) expect(blocked(p), p).toBe(true);
    for (const p of ["/_next/static/x.css", "/media/x.jpg", "/opengraph-image.png"]) expect(blocked(p), p).toBe(false);
  });
});
