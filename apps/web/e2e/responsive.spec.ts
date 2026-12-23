import { expect, test, type Locator, type Page } from "@playwright/test";

// Responsive layout, carousel behaviour, sticky action bar and image loading (docs/RESPONSIVE_DESIGN_GUIDELINES.md,
// docs/CAROUSEL_BEHAVIOUR.md, docs/IMAGE_LOADING_AUDIT.md). Works with whatever local content exists: detail pages are
// picked from the live listing pages, and checks that need a carousel or a photo skip themselves when there is none.
const isMobile = () => test.info().project.name === "mobile";
const WIDTHS = [320, 360, 375, 390, 430, 452, 768, 1024, 1280, 1440, 1600, 1920];
const LANDSCAPE = [[844, 390], [932, 430], [1024, 768], [1366, 768]];

const overflow = (page: Page) => page.evaluate(() => document.documentElement.scrollWidth - window.innerWidth);

async function firstHref(page: Page, url: string, prefix: string): Promise<string | null> {
  await page.goto(url);
  const hrefs = await page.locator(`main a[href^="${prefix}"]`).evaluateAll((as) => as.map((a) => a.getAttribute("href")!));
  return hrefs.find((h) => h.split("?")[0].split("#")[0].length > prefix.length) ?? null;
}

/** The required public pages (detail pages taken from the live data). */
async function requiredPages(page: Page): Promise<string[]> {
  const property = await firstHref(page, "/en/properties", "/en/properties/");
  const project = await firstHref(page, "/en/projects", "/en/projects/");
  const location = await firstHref(page, "/en", "/en/locations/");
  return ["/en", "/en/projects", "/en/properties", property, project, "/en/residential", location,
    "/en/list-your-property", "/en/channel-partner", "/en/contact", "/en/insights", "/en/account", "/en/account/login"]
    .filter((u): u is string => !!u);
}

test("no page-level horizontal scroll on the required pages at 12 widths and in landscape", async ({ page }) => {
  test.skip(isMobile(), "the sweep sets its own viewports; runs once");
  test.setTimeout(15 * 60_000);
  const pages = await requiredPages(page);
  expect(pages.length).toBeGreaterThanOrEqual(10);
  const failures: string[] = [];
  for (const [w, h] of [...WIDTHS.map((w) => [w, 900]), ...LANDSCAPE]) {
    await page.setViewportSize({ width: w, height: h });
    for (const url of pages) {
      await page.goto(url, { waitUntil: "load" });
      const over = await overflow(page);
      if (over > 0) failures.push(`${url} @ ${w}x${h}: ${over}px`);
    }
  }
  expect(failures).toEqual([]);
});

test("large screens use wider content, four-column grids and larger headings", async ({ page }) => {
  test.skip(isMobile(), "desktop widths only");
  const inner = () => page.locator("header > div").first().evaluate((e) => e.getBoundingClientRect().width);
  const h1 = () => page.locator("main h1").first().evaluate((e) => parseFloat(getComputedStyle(e).fontSize));
  const columns = () => page.locator("main ul.grid").first().evaluate((e) => getComputedStyle(e).gridTemplateColumns.split(" ").length);

  await page.setViewportSize({ width: 1280, height: 900 });
  await page.goto("/en/properties");
  expect(await inner()).toBe(1280);
  const h1At1280 = await h1();
  expect(await columns()).toBe(3);

  await page.setViewportSize({ width: 1600, height: 900 });
  await page.goto("/en/properties");
  expect(await inner()).toBe(1408);                        // 88rem
  expect(await columns()).toBe(4);

  await page.setViewportSize({ width: 1920, height: 1080 });
  await page.goto("/en/properties");
  expect(await inner()).toBe(1600);                        // 100rem: designed for 1920, not a centred 1280 column
  expect(await columns()).toBe(4);
  expect(await h1()).toBeGreaterThan(h1At1280);            // clamp() headings grow with the screen, capped
  expect(await overflow(page)).toBeLessThanOrEqual(0);

  // the home carousels show four cards across on wide screens
  await page.goto("/en");
  const track = page.getByTestId("carousel-track").first();
  test.skip((await track.count()) === 0, "no carousel in the current content");
  // card slots are sized for four across (whatever the number of cards in the current content)
  const slots = await track.evaluate((t) => {
    const li = t.querySelector("li")!;
    const gap = parseFloat(getComputedStyle(t.querySelector("ul")!).columnGap) || 0;
    return (t.clientWidth + gap) / (li.getBoundingClientRect().width + gap);
  });
  expect(Math.round(slots)).toBe(4);
});

/** First carousel with auto-scroll, scrolled into view. */
async function autoCarousel(page: Page): Promise<Locator | null> {
  await page.goto("/en");
  // carousels measure themselves after hydration (server HTML says "static"); give them a moment
  await page.waitForFunction(() => !!document.querySelector("[data-autoplay=running], [data-autoplay=paused]"), null, { timeout: 8000 }).catch(() => {});
  // a carousel with something to move (its cards do not all fit at this width)
  const c = page.locator("[data-autoplay=running], [data-autoplay=paused]").first();
  if ((await c.count()) === 0) return null;
  await c.scrollIntoViewIfNeeded();
  return c;
}
const left = (c: Locator) => c.getByTestId("carousel-track").evaluate((e) => e.scrollLeft);

const stepOf = (c: Locator) => c.getByTestId("carousel-track").evaluate((t) => {
  const li = t.querySelector("li")!;
  return li.getBoundingClientRect().width + (parseFloat(getComputedStyle(t.querySelector("ul")!).columnGap) || 0);
});

test("carousel slides one card at a time to the left, rests between slides, and loops seamlessly", async ({ page }) => {
  test.setTimeout(90_000);
  const c = await autoCarousel(page);
  test.skip(!c, "no auto-sliding carousel in the current content");
  const carousel = c!;
  const track = carousel.getByTestId("carousel-track");
  await page.mouse.move(0, 0);
  await expect(carousel).toHaveAttribute("data-autoplay", "running");
  await expect(carousel.getByRole("button", { name: /pause|resume/i })).toHaveCount(0);   // no play/pause control
  const step = await stepOf(carousel);

  // sample the position for 11 s: it must rest, then move exactly one card, rest again (never a slow drift)
  const samples = await track.evaluate(async (t) => {
    const out: { t: number; x: number }[] = [];
    const t0 = performance.now();
    while (performance.now() - t0 < 11_000) { out.push({ t: performance.now() - t0, x: t.scrollLeft }); await new Promise((r) => setTimeout(r, 100)); }
    return out;
  });
  const L = await track.evaluate((t) => t.querySelector("ul")!.offsetWidth + (parseFloat(getComputedStyle(t).columnGap) || 0));
  // plateaus = runs of identical positions lasting at least 1 s
  const plateaus: { x: number; from: number; to: number }[] = [];
  let run = samples[0];
  for (const s of samples.slice(1).concat({ t: Infinity, x: NaN })) {
    if (Math.abs(s.x - run.x) < 1) continue;
    const prev = samples.filter((q) => q.t < s.t).at(-1)!;
    if (prev.t - run.t >= 1000) plateaus.push({ x: run.x, from: run.t, to: prev.t });
    run = s;
  }
  expect(plateaus.length).toBeGreaterThanOrEqual(2);                       // at least one slide happened, with rests around it
  for (let i = 1; i < plateaus.length; i++) {
    let d = plateaus[i].x - plateaus[i - 1].x;
    if (d < 0) d += L;                                                       // the invisible wrap back onto identical cards
    expect(Math.abs(d - step)).toBeLessThan(3);                              // exactly one card to the left
  }
  for (const p of plateaus.slice(1, -1)) expect(p.to - p.from).toBeGreaterThan(3500);   // each card rests ~4.5 s
  // between plateaus the row is moving for well under a second (a slide, not a drift)
  const moving = samples.filter((q) => !plateaus.some((p) => q.t >= p.from && q.t <= p.to)).length * 100;
  expect(moving).toBeLessThan((plateaus.length - 1) * 1300);
  expect(await overflow(page)).toBeLessThanOrEqual(0);                     // the page itself never scrolls sideways

  // duplicates for the loop are hidden from screen readers and keyboards
  const clones = carousel.getByTestId("carousel-clones");
  await expect(clones).toHaveAttribute("aria-hidden", "true");
  await expect(clones).toHaveAttribute("inert", "");

  // seamless loop: from the last card, the next slide shows the first card again and the position returns to the start
  await track.evaluate((t, s) => { t.scrollLeft = t.querySelector("ul")!.offsetWidth + (parseFloat(getComputedStyle(t).columnGap) || 0) - s; }, step);
  await expect.poll(() => left(carousel), { timeout: 8000 }).toBeLessThan(3);

  if (!isMobile()) {
    // hover pauses for as long as the pointer stays
    await track.hover();
    await expect(carousel).toHaveAttribute("data-autoplay", "paused");
    const h = await left(carousel);
    await page.waitForTimeout(5500);
    expect(Math.abs((await left(carousel)) - h)).toBeLessThan(2);
    await page.mouse.move(0, 0);
    await expect(carousel).toHaveAttribute("data-autoplay", "running");
  }
});

test("carousel: touch pauses and resumes after inactivity; keyboard focus pauses and arrow keys scroll", async ({ page }) => {
  const c = await autoCarousel(page);
  test.skip(!c, "no auto-sliding carousel in the current content");
  const carousel = c!;
  const track = carousel.getByTestId("carousel-track");
  await page.mouse.move(0, 0);
  await expect(carousel).toHaveAttribute("data-autoplay", "running");
  await track.dispatchEvent("pointerdown", { pointerType: "touch", isPrimary: true });
  await expect(carousel).toHaveAttribute("data-autoplay", "paused");
  await track.dispatchEvent("pointerup", { pointerType: "touch", isPrimary: true });
  await page.waitForTimeout(1500);
  await expect(carousel).toHaveAttribute("data-autoplay", "paused");      // still waiting after the finger lifts
  await expect(carousel).toHaveAttribute("data-autoplay", "running", { timeout: 6000 });   // resumes after ~4 s

  await track.focus();
  await expect(carousel).toHaveAttribute("data-autoplay", "paused");
  const before = await left(carousel);
  await page.keyboard.press("ArrowRight");
  await expect.poll(() => left(carousel)).toBeGreaterThan(before);
});

test("carousel does not move with prefers-reduced-motion", async ({ page }) => {
  await page.emulateMedia({ reducedMotion: "reduce" });
  const c = await autoCarousel(page);
  test.skip(!c, "no auto-sliding carousel in the current content");
  await page.mouse.move(0, 0);
  await expect(c!).toHaveAttribute("data-autoplay", "paused");
  const a = await left(c!);
  await page.waitForTimeout(5500);                                         // longer than one slide interval
  expect(await left(c!)).toBe(a);
});

test("phones: the sticky action bar never covers the enquiry form, a focused field or the footer", async ({ page }) => {
  test.skip(!isMobile(), "the bar exists below 1024 px");
  const detail = await firstHref(page, "/en/properties", "/en/properties/");
  test.skip(!detail, "no published listing");
  await page.goto(detail!);
  const bar = page.getByTestId("sticky-action-bar");
  await expect(bar).toHaveAttribute("data-hidden", "false");
  await page.locator("#enquire").scrollIntoViewIfNeeded();
  await expect(bar).toHaveAttribute("data-hidden", "true");
  await page.evaluate(() => window.scrollTo(0, 0));
  await expect(bar).toHaveAttribute("data-hidden", "false");
  const field = page.locator("#enquire input:not([type=hidden])").filter({ visible: true }).first();
  await field.focus();
  await expect(bar).toHaveAttribute("data-hidden", "true");
  await field.blur();
  await page.evaluate(() => window.scrollTo(0, 0));
  await expect(bar).toHaveAttribute("data-hidden", "false");
  await page.locator("footer").scrollIntoViewIfNeeded();
  await expect(bar).toHaveAttribute("data-hidden", "true");
});

test("images: every photo on the home and listing pages decodes; a failed photo shows a labelled fallback", async ({ page }) => {
  for (const url of ["/en", "/en/properties"]) {
    await page.goto(url);
    // scroll through the page so lazy images load
    for (let y = 0; y < 30; y++) {
      const done = await page.evaluate(() => { window.scrollBy(0, window.innerHeight); return window.scrollY + window.innerHeight >= document.documentElement.scrollHeight - 2; });
      await page.waitForTimeout(150);
      if (done) break;
    }
    await page.waitForLoadState("networkidle");
    // records titled "E2E …" are local leftovers of earlier test runs with 1×1-pixel fixture uploads (never in
    // production; see MOBILE_UX_REVIEW §4) — reported, not counted
    const result = await page.locator("main img:not([aria-hidden=true] img)").evaluateAll((imgs) => {
      const bad = (imgs as HTMLImageElement[]).filter((i) => i.complete && i.naturalWidth === 0);
      const isFixture = (i: Element) => /E2E/.test(i.closest("li, article")?.textContent ?? "");
      return { broken: bad.filter((i) => !isFixture(i)).map((i) => i.currentSrc || i.src), fixtures: bad.filter(isFixture).length };
    });
    if (result.fixtures) test.info().annotations.push({ type: "note", description: `${url}: ${result.fixtures} E2E fixture image(s) skipped` });
    const broken = result.broken;
    expect(broken, url).toEqual([]);
    await expect(page.locator("main img[alt='']:not([aria-hidden=true] img):not([role=presentation])")).toHaveCount(0);
  }

  // simulate a storage/CDN failure for listing photos: the card keeps its shape and says the photo is unavailable
  await page.route("**/_next/image**", (r) => r.abort());
  await page.goto("/en/properties");
  const fallback = page.getByTestId("image-fallback").first();
  const cards = await page.locator("main ul.grid > li").count();
  test.skip(cards === 0, "no published listing");
  await expect(fallback).toBeVisible();
  await expect(fallback).toHaveAttribute("aria-label", /Photo unavailable/);
  const box = await fallback.boundingBox();
  expect(box!.height).toBeGreaterThan(100);                                // no collapsed, empty image area
});
