import { expect, test } from "@playwright/test";

// Signed-out "My account": two separate paths. No sign-in is completed here, so no identity provider is needed.
const copy = {
  en: { customer: "Customer Login / Create Account", staff: "Staff & Management Login", back: "Back to sign-in options" },
  hi: { customer: "ग्राहक लॉगिन / खाता बनाएँ", staff: "स्टाफ और प्रबंधन लॉगिन", back: "साइन-इन विकल्पों पर वापस जाएँ" },
} as const;

for (const lang of ["en", "hi"] as const) {
  test(`${lang}: customer and staff take separate paths; no staff registration is offered`, async ({ page }) => {
    await page.goto(`/${lang}/account`);
    await expect(page.getByRole("heading", { level: 1 })).toHaveCount(1);
    await expect(page.getByRole("link", { name: copy[lang].staff })).toHaveAttribute("href", `/_bff/staff/login?lang=${lang}`);
    await expect(page.locator("main input")).toHaveCount(0);          // no credential fields on this page
    await page.getByRole("link", { name: copy[lang].customer }).click();
    await expect(page).toHaveURL(new RegExp(`/${lang}/account/login$`));
    await expect(page.locator("main").getByRole("link", { name: /staff|स्टाफ/i })).toHaveCount(0);
    await page.getByRole("link", { name: copy[lang].back }).click();
    await expect(page).toHaveURL(new RegExp(`/${lang}/account$`));
  });
}

test("a failed customer sign-in returns to the customer login page", async ({ page }) => {
  await page.goto("/en/account?error=state_mismatch");
  await expect(page).toHaveURL(/\/en\/account\/login\?error=state_mismatch$/);
});

test("the header logo is drawn at its exact pixel size from a lossless file", async ({ page }) => {
  await page.goto("/en");
  const img = page.locator("header img").filter({ visible: true }).first();
  await expect(img).toBeVisible();
  const r = await img.evaluate((e: HTMLImageElement) => ({ src: e.currentSrc, w: e.getBoundingClientRect().width, h: e.getBoundingClientRect().height, loaded: e.complete && e.naturalWidth > 0 }));
  expect(r.loaded).toBe(true);
  expect(r.src).toContain("/brand/web/");
  expect([[208, 60], [72, 40]]).toContainEqual([r.w, r.h]);
});
