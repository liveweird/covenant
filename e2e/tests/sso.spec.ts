import type { Page } from "@playwright/test";
import { accountMenu, apiAsAdmin, expect, login, signOut, test, uniqueText } from "./helpers";

test.beforeEach(async ({ request }) => {
  test.skip(process.env.E2E_SSO !== "1", "Run against the isolated SSO Compose overlay");
  const options = await request.get("/api/v1/login/options");
  expect(options.ok()).toBe(true);
  expect(await options.json()).toEqual({ sso: { label: "Okta" } });
});

async function openProvider(page: Page) {
  await page.getByRole("button", { name: "Sign in with Okta", exact: true }).click();
  await expect(page.getByRole("heading", { name: "Stub identity provider" })).toBeVisible();
}

async function useIdentity(page: Page, email: string) {
  await page.getByRole("textbox", { name: "Email" }).fill(email);
  await page.getByRole("textbox", { name: "Name" }).fill("Provider name");
  await page.getByRole("button", { name: "Continue" }).click();
}

test("Okta links an approved user, restores the requested page and signs out at the provider", async ({ page }) => {
  const { api } = await apiAsAdmin();
  const name = uniqueText("E2E SSO");
  const email = `${name.toLowerCase().replaceAll(" ", "-")}@covenant.local`;
  const password = uniqueText("e2e-password");
  const created = await api.post("/api/v1/users", { data: { name, email, password, roles: [] } });
  expect(created.status()).toBe(201);
  const { id } = (await created.json()) as { id: number };
  try {
    const unapproved = await api.put(`/api/v1/users/${id}`, {
      data: { name, email, roles: [], ssoEmailLinkAllowed: false },
    });
    expect(unapproved.status()).toBe(204);
    await login(page);
    await page.goto(`/users/${id}/edit`);
    const approval = page.getByRole("checkbox", { name: "Allow single sign-on to link by email" });
    await expect(approval).toBeVisible();
    await approval.check();
    await page.getByRole("button", { name: "Save", exact: true }).click();
    await expect(page).toHaveURL(/\/users$/);
    await signOut(page);
    await expect(page).toHaveURL(/\/login$/);

    await page.goto("/contracts");
    await openProvider(page);
    await useIdentity(page, email);
    await expect(page).toHaveURL(/\/contracts$/);
    await expect(accountMenu(page)).toBeVisible();
    const user = await api.get(`/api/v1/users/${id}`);
    expect(await user.json()).toMatchObject({ name, sso: true, hasPassword: true });

    await Promise.all([
      page.waitForRequest((request) => new URL(request.url()).pathname === "/logout" && request.isNavigationRequest()),
      signOut(page),
    ]);
    await expect(page.getByRole("button", { name: "Sign in with Okta", exact: true })).toBeVisible();
    await expect(page).toHaveURL(/\/login$/);
    // The provider asks for an identity again, proving its own cookie was cleared.
    await openProvider(page);
    await login(page, email, password);
  } finally {
    await api.delete(`/api/v1/users/${id}`);
    await api.dispose();
  }
});

test("Okta declines an unknown account when automatic provisioning is disabled", async ({ page }) => {
  await page.goto("/login");
  await openProvider(page);
  await useIdentity(page, `${uniqueText("unknown-sso")}@covenant.local`);
  await expect(page.getByRole("alert")).toContainText("This account cannot sign in through single sign-on.");
  await expect(page).toHaveURL(/\/login$/);
  await expect(page.getByRole("button", { name: "Sign in", exact: true })).toBeVisible();
});
