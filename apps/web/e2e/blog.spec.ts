import { expect, test } from "@playwright/test";
import { signIn, signOut } from "./staff-helpers";

// Blog: CRM workflow (draft, schedule, publish, archive), article page SEO in both languages, listing rules, old
// "Insights" addresses. Self-provisioning; everything it publishes is archived again.
const tag = `${Date.now()}`.slice(-7);
const isMobile = () => test.info().project.name === "mobile";

test("director writes, schedules and publishes a bilingual article with complete SEO data", async ({ page, request }) => {
  test.skip(isMobile(), "CRM publishing runs once (desktop)");
  test.setTimeout(180_000);
  await signIn(page, "director");
  await page.goto("/en/staff/content/articles/new");
  const f = page.getByTestId("article-form");
  await f.getByLabel("Category").selectOption("noida");
  await f.getByLabel("Author name").fill("UNAVORA team");
  const en = f.locator("fieldset[lang=en]"), hi = f.locator("fieldset[lang=hi]");
  await en.getByLabel("Title", { exact: true }).fill(`E2E blog ${tag}`);
  await expect(en.getByLabel("URL slug")).toHaveValue(`e2e-blog-${tag}`);   // suggested from the title
  await en.getByLabel("Summary").fill("Test summary");
  await en.getByLabel(/^Text/).fill(`Intro **bold** with [a link](/properties).\n\n## First step\n- One\n\n## Second step\n1. Two\n\n## Third step\nEnd <script>alert(1)</script>`);
  await en.getByLabel("Tags").fill(`E2E ${tag}, Home loan`);
  await en.getByText("Search and sharing").click();
  await en.getByLabel("SEO title").fill(`E2E SEO title ${tag}`);
  await en.getByLabel("Meta description").fill("E2E meta description");
  await hi.getByLabel("Title", { exact: true }).fill(`परीक्षण लेख ${tag}`);
  await hi.getByLabel("URL slug").fill("Not A Slug");
  await hi.getByLabel(/^Text/).fill("हिन्दी पाठ।");
  await f.getByRole("button", { name: "Save" }).click();
  await expect(page).toHaveURL(/articles\/new$/);   // the browser refuses the invalid slug
  await hi.getByLabel("URL slug").fill(`e2e-lekh-${tag}`);
  await f.getByRole("button", { name: "Save" }).click();
  await expect(page.getByTestId("article-status")).toHaveText("Draft");
  const editor = page.url().split("?")[0];
  const url = `/en/blog/e2e-blog-${tag}`;
  expect((await request.get(url)).status()).toBe(404);

  // a failed save keeps the typed text
  await page.goto("/en/staff/content/articles/new");
  await f.getByLabel("Author name").fill("UNAVORA team");
  await en.getByLabel("Title", { exact: true }).fill("Second article");
  await en.getByLabel("URL slug").fill(`e2e-blog-${tag}`);
  await en.getByLabel(/^Text/).fill("Long text that must not be lost");
  await f.getByRole("button", { name: "Save" }).click();
  await expect(page.getByTestId("form-error")).toContainText("already used");
  await expect(en.getByLabel(/^Text/)).toHaveValue("Long text that must not be lost");

  // scheduled: visible to staff, not to the public or the sitemap
  await page.goto(editor);
  const publish = page.getByTestId("article-publish");
  // unsaved edits cannot be lost by publishing the stored text
  await en.getByLabel("Summary").fill("Better summary");
  await expect(publish).toBeHidden();
  await expect(page.getByTestId("unsaved")).toBeVisible();
  await f.getByRole("button", { name: "Save" }).click();
  await expect(publish).toBeVisible();
  await expect(en.getByLabel("Summary")).toHaveValue("Better summary");
  await publish.getByLabel(/checked its facts/).check();
  await publish.getByLabel(/Go live at/).fill(new Date(Date.now() + 2 * 86400_000 + 5.5 * 3600_000).toISOString().slice(0, 16));
  await publish.getByRole("button", { name: "Schedule" }).click();
  await expect(page.getByTestId("article-status")).toHaveText("Scheduled");
  expect((await request.get(url)).status()).toBe(404);
  expect(await (await request.get("/sitemap.xml")).text()).not.toContain(url);

  await publish.getByLabel(/checked its facts/).check();
  await publish.getByRole("button", { name: "Publish" }).click();
  await expect(page.getByTestId("article-status")).toHaveText("Published");

  await page.goto(url);
  await expect(page).toHaveTitle(`E2E SEO title ${tag}`);
  await expect(page.locator("meta[name=description]")).toHaveAttribute("content", "E2E meta description");
  await expect(page.locator("link[rel=canonical]")).toHaveAttribute("href", new RegExp(`${url}$`));
  await expect(page.locator("link[hreflang=hi]")).toHaveAttribute("href", new RegExp(`/hi/blog/e2e-lekh-${tag}$`));
  await expect(page.locator("link[hreflang=x-default]")).toHaveAttribute("href", new RegExp(`${url}$`));
  await expect(page.locator("meta[property='og:type']")).toHaveAttribute("content", "article");
  await expect(page.locator("meta[property='article:published_time']")).toHaveCount(1);
  await expect(page.locator("meta[name=robots]")).not.toHaveAttribute("content", /noindex/);
  const ld = JSON.parse((await page.locator("script[type='application/ld+json']").textContent())!);
  expect(ld["@graph"].map((g: { "@type": string }) => g["@type"])).toEqual(["Article", "BreadcrumbList"]);
  expect(ld["@graph"][0]).toMatchObject({ headline: `E2E blog ${tag}`, inLanguage: "en", author: { "@type": "Organization" } });
  expect(ld["@graph"][1].itemListElement).toHaveLength(4);
  await expect(page.getByTestId("article-body").getByRole("link", { name: "a link" })).toHaveAttribute("href", "/en/properties");
  await expect(page.getByTestId("article-body")).toContainText("<script>alert(1)</script>");   // shown as text, never run
  await expect(page.getByRole("navigation", { name: "In this article" }).getByRole("link")).toHaveCount(3);

  // tag results and the category page find it; old and cross-language addresses lead to it
  await page.getByRole("link", { name: `E2E ${tag}` }).click();
  await expect(page.getByTestId("blog-articles").getByRole("link")).toHaveCount(1);
  await expect(page.locator("meta[name=robots]")).toHaveAttribute("content", /noindex/);
  await page.goto("/en/blog/category/noida");
  await expect(page.getByRole("link", { name: `E2E blog ${tag}` })).toBeVisible();
  await expect(page.locator("link[rel=canonical]")).toHaveAttribute("href", /\/en\/blog\/category\/noida$/);
  const old = await request.get(`/en/insights/e2e-blog-${tag}`, { maxRedirects: 0 });
  expect(old.status()).toBe(308);
  expect(old.headers().location).toMatch(new RegExp(`${url}$`));
  await page.goto(`/hi/blog/e2e-blog-${tag}`);
  await expect(page).toHaveURL(new RegExp(`/hi/blog/e2e-lekh-${tag}$`));
  await expect(page.getByRole("heading", { level: 1 })).toHaveText(`परीक्षण लेख ${tag}`);

  // a new slug keeps the old address working
  await page.goto(editor);
  await en.getByLabel("URL slug").fill(`e2e-blog-renamed-${tag}`);
  await f.getByRole("button", { name: "Save" }).click();
  await expect(page).toHaveURL(/saved=1/);
  const moved = await request.get(url, { maxRedirects: 0 });
  expect(moved.status()).toBe(308);
  expect(moved.headers().location).toContain(`/en/blog/e2e-blog-renamed-${tag}`);

  await page.getByRole("button", { name: "Archive" }).click();
  await expect(page.getByTestId("article-status")).toHaveText("Archived");
  expect((await request.get(`/en/blog/e2e-blog-renamed-${tag}`)).status()).toBe(404);
  expect((await request.get(url)).status()).toBe(404);
  await signOut(page);
});

for (const lang of ["en", "hi"] as const) {
  test(`blog listing rules (${lang})`, async ({ page, request }) => {
    await page.goto(`/${lang}/blog`);
    await expect(page.getByRole("heading", { level: 1 })).toHaveText(lang === "en" ? "Real estate blog" : "रियल एस्टेट ब्लॉग");
    await expect(page.locator("link[rel=canonical]")).toHaveAttribute("href", new RegExp(`/${lang}/blog$`));
    expect(await page.evaluate(() => document.documentElement.scrollWidth - innerWidth)).toBeLessThanOrEqual(0);
    await page.getByRole("searchbox").fill("zzz-no-such-article");
    await page.getByRole("searchbox").press("Enter");
    await expect(page).toHaveURL(/q=zzz/);
    await expect(page.getByText(lang === "en" ? "No articles match your search." : "आपकी खोज से कोई लेख नहीं मिला।")).toBeVisible();
    await expect(page.locator("meta[name=robots]")).toHaveAttribute("content", /noindex/);
    for (const [path, status] of [["blog/category/real-estate-news", 200], ["blog/category/unknown", 404], ["blog?page=999", 404], ["blog/no-such-article", 404]] as const) {
      expect((await request.get(`/${lang}/${path}`)).status(), path).toBe(status);
    }
    const old = await request.get(`/${lang}/insights?q=x`, { maxRedirects: 0 });
    expect([old.status(), old.headers().location]).toEqual([308, `/${lang}/blog?q=x`]);
  });
}
