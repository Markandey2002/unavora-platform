import { describe, expect, it } from "vitest";
import { getExtraDictionary } from "../i18n/extra";
import { describeArticle, parseBlocks, parseInline, safeHref, tableOfContents } from "./articleText";
import { BLOG_CATEGORIES, categoryBySlug, categoryPath, pageLinks, pageNumber, parseTags, slugify } from "./blog";

describe("article text", () => {
  it("parses headings, lists, quotations and paragraphs (CRLF included)", () => {
    expect(parseBlocks("Intro\r\nsecond line\r\n\r\n## One\r\n- a\r\n- b\r\n1. x\r\n2. y\r\n### Sub\r\n> quoted").map((b) => b.type)).toEqual(["p", "h2", "ul", "ol", "h3", "quote"]);
    expect(tableOfContents("## **One**\n\ntext\n## [Two](/x)")).toEqual([{ id: "section-1", text: "One" }, { id: "section-2", text: "Two" }]);
  });
  it("allows only safe link targets", () => {
    for (const ok of ["/properties", "/hi/blog", "https://example.org/a?b=1", "mailto:a@example.org", "tel:+911234567890"]) expect(safeHref(ok)).toBe(ok);
    for (const bad of ["javascript:alert(1)", "//evil.example", "/\\evil.example", "http://example.org", "data:text/html,x", "properties"]) expect(safeHref(bad)).toBeNull();
    expect(parseInline("a [b](javascript:x) c")).toEqual([{ type: "text", text: "a [b](javascript:x) c" }]);
  });
  it("parses bold and links in place", () => {
    expect(parseInline("See **this** and [homes](/properties).")).toEqual([{ type: "text", text: "See " }, { type: "bold", text: "this" }, { type: "text", text: " and " },
      { type: "link", text: "homes", href: "/properties" }, { type: "text", text: "." }]);
  });
  it("builds the search description from the best available text", () => {
    expect(describeArticle("Own text", "Summary", "Body")).toBe("Own text");
    expect(describeArticle(null, "Short", "## Head\n- **item**")).toBe("Short — Head item");
    expect(describeArticle(null, null, "word ".repeat(100)).length).toBeLessThanOrEqual(160);
  });
});

describe("blog rules", () => {
  it("has a name, a page text and a unique address for every category in both languages", () => {
    expect(new Set(BLOG_CATEGORIES.map((c) => c.slug)).size).toBe(7);
    for (const lang of ["en", "hi"] as const) for (const { code, slug } of BLOG_CATEGORIES) {
      const x = getExtraDictionary(lang).insights;
      expect(x.categories[code]).toBeTruthy();
      expect(x.categoryPages[code].sub).toBeTruthy();
      expect(categoryPath(code)).toBe(`/blog/category/${slug}`);
      expect(categoryBySlug(slug)?.code).toBe(code);
    }
    expect(categoryPath("guide")).toBeNull();
  });
  it("reads page numbers strictly and lists neighbours with gaps", () => {
    expect(["3", "0", "-1", "abc", "1e3", undefined].map(pageNumber)).toEqual([3, 1, 1, 1, 1, 1]);
    expect(pageLinks(1, 1)).toEqual([1]);
    expect(pageLinks(5, 10)).toEqual([1, null, 4, 5, 6, null, 10]);
  });
  it("suggests slugs and splits tags", () => {
    expect(slugify("Buyer's Guide: Flats & Plots in Noida!")).toBe("buyers-guide-flats-and-plots-in-noida");
    expect(slugify("घर खरीदना")).toBe("");
    expect(parseTags("Noida, home loan ,,\nRERA")).toEqual(["Noida", "home loan", "RERA"]);
  });
});
