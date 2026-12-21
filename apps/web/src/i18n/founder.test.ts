import { existsSync } from "node:fs";
import { join } from "node:path";
import { describe, expect, it } from "vitest";
import { people } from "../lib/assets";
import { BRAND } from "../lib/brand";
import { FOUNDER_PATH, founderLabels, founderProfile } from "./founder";

const all = (o: unknown): string => (typeof o === "string" ? o : Array.isArray(o) ? o.map(all).join(" ") : o && typeof o === "object" ? Object.values(o).map(all).join(" ") : "");

describe("founder profile", () => {
  const p = founderProfile.en;
  const text = all(p);

  it("uses the supplied identity, the public brand and the business e-mail", () => {
    expect(p.name).toBe("Rahul Shukla");
    expect(p.designation).toBe(`Founder & Director | ${BRAND.name.en}`);
    expect(p.legalEntity).toBe("UNAVORA ANANT INFRA REAL ESTATE PVT. LTD.");
    expect(p.email).toBe("Rahul.Shukla@uainfrarealestate.com");
    expect(FOUNDER_PATH).toBe("/about/founder");
  });

  it("carries no retired brand name (the retired tagline is guarded by brand.test.ts)", () => {
    expect(text).not.toMatch(/UA INFRA REAL ESTATE(?! PVT)/);
  });

  it("adds no claims beyond the supplied biography", () => {
    // words that would signal invented achievements; none were supplied ("awarded by CISI" is supplied text)
    expect(text).not.toMatch(/\bawards?\b|award-winning|winner|ranked|crore|clients served|verified/i);
    expect(text).toContain("over eight years of combined professional experience across India and the United Arab Emirates (UAE)");
    expect(p.realEstate.cities).toEqual(["Lucknow", "Noida", "Prayagraj", "Delhi NCR"]);
  });

  it("publishes no Hindi translation until one is reviewed; uses the supplied portrait", () => {
    expect(founderProfile.hi).toBeUndefined();
    expect(founderLabels("hi").translationPending).not.toBe("");
    expect(Object.keys(founderLabels("hi")).sort()).toEqual(Object.keys(founderLabels("en")).sort());
    // owner-supplied photograph, served from public/ (never a remote URL)
    expect(people.founder?.src).toBe("/images/people/rahul-shukla-founder.jpg");
    expect(existsSync(join(__dirname, "..", "..", "public", people.founder!.src))).toBe(true);
  });
});
