import { expect, test } from "@playwright/test";

// Communication UI (2026-11-14): OTP sending / sent / cooldown / expiry / wrong code / verified, request acknowledgement,
// "Messages we sent you" and marketing withdrawal. Local stack with MOCK adapters only: the API's local profile uses
// the in-memory WhatsApp mock and Mailpit; nothing is sent to a real person.
const API = process.env.E2E_API_URL ?? "http://localhost:8080";
const TOKEN = process.env.INTERNAL_SERVICE_TOKEN ?? "local-dev-internal-token-not-a-secret";

test("OTP states, request acknowledgement, message history and marketing withdrawal", async ({ page, request }, info) => {
  test.setTimeout(120_000);
  const tag = `${info.project.name}-${Date.now()}`;
  const phone = `97${String(Date.now()).slice(-7)}${info.project.name === "mobile" ? 3 : 4}`;

  await page.goto("/en/account/login");
  await page.getByRole("link", { name: "Continue with Google" }).click();
  await page.getByLabel("Name").fill("E2E Comms Buyer");
  await page.getByLabel("Gmail address").fill(`e2e.comms.${tag}@example.test`);
  await page.getByRole("button", { name: "Continue as this test user" }).click();
  await expect(page.getByText("Your account is ready.")).toBeVisible();

  // sending -> sent (masked number), expiry countdown, resend cooldown with the button disabled
  await page.getByLabel("WhatsApp number").fill(phone);
  await page.getByRole("button", { name: "Send code" }).click();
  await expect(page.getByTestId("otp-sent")).toContainText(`ending ${phone.slice(-4)}`);
  await expect(page.getByTestId("otp-expiry")).toContainText(/Code valid for (9|10):\d\d/);
  await expect(page.getByTestId("otp-cooldown")).toContainText(/new code in \d+ s/);
  await expect(page.getByTestId("otp-send")).toBeDisabled();

  // wrong code -> error, code field stays
  const inbox = await request.get(`${API}/internal/v1/dev/mock-whatsapp/latest?phone=${phone}`, { headers: { "X-Internal-Service-Token": TOKEN } });
  const { code } = await inbox.json();
  await page.getByLabel("6-digit code").fill(code === "000000" ? "111111" : "000000");
  await page.getByRole("button", { name: "Verify", exact: true }).click();
  await expect(page.getByTestId("otp-error")).toHaveText("The code is not correct.");

  // correct code -> verified confirmation
  await page.getByLabel("6-digit code").fill(code);
  await page.getByRole("button", { name: "Verify", exact: true }).click();
  await expect(page.getByTestId("whatsapp-verified")).toContainText("You can now send requests");

  // callback request with optional marketing consent -> acknowledgement says how the customer will be informed
  await page.reload();
  await page.getByLabel(/agree to be contacted about this request/).check();
  await page.getByLabel(/property updates and offers/).check();
  await page.getByRole("button", { name: "Send request" }).click();
  await expect(page.getByRole("status").filter({ hasText: "LEAD-" })).toContainText("confirmation by e-mail");

  // the local notification worker (poll 5 s) sends through Mailpit / mock WhatsApp; history appears on the account
  await expect(async () => {
    await page.reload();
    await expect(page.getByTestId("my-messages")).toContainText("Callback request received", { timeout: 1000 });
  }).toPass({ timeout: 45_000 });
  await expect(page.getByTestId("my-messages")).toContainText("WhatsApp");
  await expect(page.getByTestId("my-messages")).not.toContainText(phone.slice(0, 6));   // masked

  // marketing withdrawal; service contact stays
  await expect(page.getByTestId("marketing-state")).toContainText("You agreed to receive offers");
  await page.getByRole("button", { name: "Stop offers and updates" }).click();
  await expect(page.getByRole("status").filter({ hasText: "will not receive offers" })).toBeVisible();
  await page.reload();
  await expect(page.getByTestId("marketing-state")).toContainText("You do not receive offers");
});
