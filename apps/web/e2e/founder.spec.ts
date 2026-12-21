import { expect, test } from "@playwright/test";

// "Meet Our Founder & Director" (/[lang]/about/founder). Runs on the mobile and desktop projects.
const isMobile = () => test.info().project.name === "mobile";

test("founder page: profile, sections, portrait, e-mail and SEO", async ({ page }) => {
  await page.goto("/en/about/founder");
  await expect(page).toHaveTitle(/Rahul Shukla — Founder & Director/);
  await expect(page.locator("h1")).toHaveCount(1);
  await expect(page.locator("h1")).toContainText("Meet Our Founder & Director");
  await expect(page.locator("h1")).toContainText("Rahul Shukla");
  await expect(page.getByText("Founder & Director | UNAVORA ANANT REAL ESTATE")).toBeVisible();
  await expect(page.getByText("UNAVORA ANANT INFRA REAL ESTATE PVT. LTD.")).toBeVisible();
  for (const h of ["Meet Our Founder", "Academic Excellence & International Qualifications", "Banking, Wealth Management & Financial Leadership",
    "Real Estate Expertise & Strategic Vision", "A Message from Our Founder"]) {
    await expect(page.getByRole("heading", { level: 2, name: h, exact: true })).toBeAttached();
  }
  // the owner-supplied photograph, loaded, with descriptive alt text; no placeholder
  const portrait = page.getByRole("img", { name: /^Rahul Shukla, Founder & Director, standing beside a car/ });
  await expect(portrait).toBeVisible();
  expect(await portrait.evaluate((i: HTMLImageElement) => i.complete && i.naturalWidth > 0)).toBe(true);
  await expect(page.getByTestId("founder-portrait-placeholder")).toHaveCount(0);
  // founder's message as a quotation with a signature
  await expect(page.locator("#founder-message blockquote")).toContainText("trust defines every relationship");
  await expect(page.locator("#founder-message figcaption")).toContainText("Rahul Shukla");
  // retired brand wording is not shown
  await expect(page.locator("main")).not.toContainText(/UA INFRA REAL ESTATE(?! PVT)|Building Trust|Inspiring Growth/);
  // e-mail links
  await expect(page.getByTestId("founder-email")).toHaveAttribute("href", "mailto:Rahul.Shukla@uainfrarealestate.com");
  await page.getByRole("link", { name: "Read his message" }).click();
  await expect(page).toHaveURL(/#founder-message$/);
  // SEO: canonical, English-only hreflang (no reviewed Hindi), structured data
  await expect(page.locator("link[rel=canonical]")).toHaveAttribute("href", /\/en\/about\/founder$/);
  await expect(page.locator("link[rel=alternate][hreflang=en]")).toHaveAttribute("href", /\/en\/about\/founder$/);
  await expect(page.locator("link[rel=alternate][hreflang=hi]")).toHaveCount(0);
  await expect(page.locator("meta[property='og:title']")).toHaveAttribute("content", /Rahul Shukla/);
  await expect(page.locator("meta[name=robots]")).toHaveCount(0);
  const ld = JSON.parse((await page.locator("script[type='application/ld+json']").first().textContent()) ?? "{}");
  expect(ld["@type"]).toBe("ProfilePage");
  expect(ld.mainEntity.name).toBe("Rahul Shukla");
});

test("founder page: Hindi shows the English text with a pending-translation note and is not indexed", async ({ page }) => {
  await page.goto("/hi/about/founder");
  await expect(page.getByTestId("translation-pending")).toContainText("हिन्दी अनुवाद समीक्षा के लिए लंबित");
  await expect(page.locator("main [lang=en]").first()).toContainText("Rahul Shukla");
  await expect(page.locator("meta[name=robots]")).toHaveAttribute("content", /noindex/);
  await expect(page.locator("link[rel=alternate][hreflang=hi]")).toHaveCount(0);
});

test("founder page is reachable from the menu and the footer", async ({ page }) => {
  await page.goto("/en/about");
  if (isMobile()) {
    await page.getByRole("button", { name: "Open menu" }).click();
    await page.getByRole("dialog", { name: "Main navigation" }).getByRole("link", { name: "Founder & Director" }).click();
  } else {
    await page.locator("header nav").getByRole("link", { name: "About us" }).first().hover();
    await page.locator("header nav").getByRole("link", { name: "Founder & Director" }).click();
  }
  await expect(page).toHaveURL(/\/en\/about\/founder$/);
  await expect(page.locator("h1")).toContainText("Rahul Shukla");

  await page.goto("/en");
  if (isMobile()) await page.locator("footer details summary", { hasText: "Company" }).click();
  await page.locator("footer").getByRole("link", { name: "Founder & Director" }).filter({ visible: true }).click();
  await expect(page).toHaveURL(/\/en\/about\/founder$/);
});

test("founder page has no horizontal overflow from 320 px to desktop", async ({ page }) => {
  test.skip(isMobile(), "viewport sweep runs once");
  for (const width of [320, 390, 768, 1024, 1280, 1440, 1920]) {
    await page.setViewportSize({ width, height: 900 });
    for (const lang of ["en", "hi"]) {
      await page.goto(`/${lang}/about/founder`);
      const over = await page.evaluate(() => document.documentElement.scrollWidth - window.innerWidth);
      expect(over, `${lang} at ${width}px`).toBeLessThanOrEqual(0);
    }
  }
});
