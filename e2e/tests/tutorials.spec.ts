import { accountMenu, expect, login, test } from "./helpers";

const REFRESH_PATH = "/api/v1/refresh";

async function openTutorialLibrary(page: Parameters<typeof accountMenu>[0]) {
  await accountMenu(page).click();
  await page.getByRole("menuitem", { name: "Tutorials", exact: true }).click();
  const library = page.getByRole("dialog", { name: "Tutorials", exact: true });
  await expect(library).toBeVisible();
  return library;
}

async function expectTutorialStep(page: Parameters<typeof accountMenu>[0], current: number, total: number) {
  const step = page.getByRole("dialog");
  await expect(step).toBeVisible();
  await expect(step).toHaveAccessibleName(/\S/);
  await expect(step.getByText(`Step ${current} of ${total}`, { exact: true })).toBeVisible();
  return step;
}

async function tutorialTotal(page: Parameters<typeof accountMenu>[0]) {
  const progress = page.getByRole("dialog").getByText(/^Step 1 of \d+$/);
  await expect(progress).toBeVisible();
  const match = (await progress.textContent())?.match(/of (\d+)$/);
  expect(match).not.toBeNull();
  return Number(match![1]);
}

test("tutorials explain every navigation section without changing workspace data", async ({ page }) => {
  await login(page);
  const writes: string[] = [];
  page.on("request", (request) => {
    const url = new URL(request.url());
    if (url.pathname.startsWith("/api/v1/") && request.method() !== "GET" && url.pathname !== REFRESH_PATH) {
      writes.push(`${request.method()} ${url.pathname}`);
    }
  });

  // The contextual help launcher belongs immediately before Search, including at phone width.
  await page.setViewportSize({ width: 320, height: 844 });
  const header = page.getByRole("banner");
  const help = header.getByRole("button", { name: "How this page works", exact: true });
  const search = header.getByRole("button", { name: "Search and jump to…", exact: true });
  const notifications = header.getByRole("button", { name: /^Notifications/ });
  await expect.poll(async () => {
    const [helpBox, searchBox, notificationsBox, accountBox] = await Promise.all([
      help.boundingBox(), search.boundingBox(), notifications.boundingBox(), accountMenu(page).boundingBox(),
    ]);
    return Boolean(helpBox && searchBox && notificationsBox && accountBox &&
      helpBox.x + helpBox.width <= searchBox.x && searchBox.x + searchBox.width <= notificationsBox.x &&
      notificationsBox.x + notificationsBox.width <= accountBox.x &&
      accountBox.x + accountBox.width <= 320);
  }).toBe(true);

  let library = await openTutorialLibrary(page);
  const catalog = library.getByRole("heading", { name: "Catalog", exact: true }).locator("..");
  const registries = library.getByRole("heading", { name: "Registries", exact: true }).locator("..");
  const administration = library.getByRole("heading", { name: "Administration", exact: true }).locator("..");
  await expect(catalog.getByRole("button", { name: "Hierarchy", exact: true })).toBeVisible();
  await expect(catalog.getByRole("button", { name: "Contracts", exact: true })).toBeVisible();
  await expect(registries.getByRole("button", { name: "Environments", exact: true })).toBeVisible();
  await expect(administration.getByRole("button", { name: "Users", exact: true })).toBeVisible();
  await expect(library.getByRole("button", { name: "Quick app tour", exact: true })).toBeVisible();

  // The overview is replayable, navigates both ways, and does not leave the current route.
  const quickTourUrl = page.url();
  await library.getByRole("button", { name: "Quick app tour", exact: true }).click();
  let step = await expectTutorialStep(page, 1, 4);
  await step.getByRole("button", { name: "Next", exact: true }).click();
  step = await expectTutorialStep(page, 2, 4);
  await step.getByRole("button", { name: "Back", exact: true }).click();
  await expectTutorialStep(page, 1, 4);
  for (let current = 1; current < 4; current += 1) {
    step = await expectTutorialStep(page, current, 4);
    await step.getByRole("button", { name: "Next", exact: true }).click();
  }
  step = await expectTutorialStep(page, 4, 4);
  await step.getByRole("button", { name: "Done", exact: true }).click();
  await expect(page.getByRole("dialog")).toHaveCount(0);
  expect(page.url()).toBe(quickTourUrl);

  // The page launcher runs the guide in place, spotlights the heading, and restores focus.
  await page.setViewportSize({ width: 1280, height: 800 });
  const desktopSearch = header.getByRole("button", { name: /^Search or jump to a page/ });
  await expect.poll(async () => {
    const [helpBox, searchBox, notificationsBox] = await Promise.all([
      help.boundingBox(), desktopSearch.boundingBox(), notifications.boundingBox(),
    ]);
    return Boolean(helpBox && searchBox && notificationsBox && helpBox.x > 640 &&
      helpBox.x + helpBox.width <= searchBox.x &&
      searchBox.x + searchBox.width <= notificationsBox.x &&
      notificationsBox.x - (searchBox.x + searchBox.width) <= 16);
  }).toBe(true);
  await help.click();
  const hierarchyTotal = await tutorialTotal(page);
  await expect(page.getByTestId("spotlight").locator("path").nth(1)).toBeAttached();
  await page.keyboard.press("Escape");
  await expect(page.getByRole("dialog")).toHaveCount(0);
  await expect(help).toBeFocused();

  await help.click();
  let sawIllustration = false;
  for (let current = 1; current <= hierarchyTotal; current += 1) {
    step = await expectTutorialStep(page, current, hierarchyTotal);
    const illustration = step.getByRole("figure");
    if (await illustration.count()) {
      await expect(illustration).toBeVisible();
      await expect(illustration).toHaveAccessibleName(/\S/);
      await expect(step.getByRole("button", { name: "Next", exact: true })).toBeFocused();
      await test.info().attach("Hierarchy guide on desktop", {
        body: await page.screenshot(), contentType: "image/png",
      });
      sawIllustration = true;
    }
    await step.getByRole("button", { name: current === hierarchyTotal ? "Done" : "Next", exact: true }).click();
  }
  expect(sawIllustration).toBe(true);
  await expect(help).toBeFocused();

  // Outside a sidebar landing page the same icon opens the full chooser.
  await page.goto("/changelog");
  await expect(page.getByRole("heading", { name: "Changelog", exact: true })).toBeVisible();
  const libraryLauncher = header.getByRole("button", { name: "Tutorials", exact: true });
  await libraryLauncher.click();
  library = page.getByRole("dialog", { name: "Tutorials", exact: true });
  await expect(library).toBeVisible();
  await page.keyboard.press("Escape");
  await expect(libraryLauncher).toBeFocused();

  // The chooser takes the user to the feature before opening its contextual guide.
  await libraryLauncher.click();
  await library.getByRole("button", { name: "Contracts", exact: true }).click();
  await expect(page).toHaveURL(/\/contracts$/);
  const contractsGuide = await expectTutorialStep(page, 1, await tutorialTotal(page));
  await expect(contractsGuide.getByRole("figure")).toBeVisible();
  await expect(contractsGuide.getByRole("button", { name: "Next", exact: true })).toBeFocused();
  await page.goBack();
  await expect(page).toHaveURL(/\/changelog$/);
  await expect(page.getByRole("dialog")).toHaveCount(0);
  await expect(libraryLauncher).toBeFocused();

  // Use this browser's saved theme and locale without changing the seed account.
  await page.evaluate(() => {
    localStorage.setItem("covenant.lang", "pl");
    localStorage.setItem("mantine-color-scheme-value", "dark");
  });
  await page.setViewportSize({ width: 320, height: 440 });
  await page.goto("/toadie-connections");
  await page.getByRole("button", { name: "Jak działa ta strona", exact: true }).click();
  const polishGuide = page.getByRole("dialog");
  await expect(polishGuide.getByText("Krok 1 z 3", { exact: true })).toBeVisible();
  await expect(polishGuide).toBeInViewport({ ratio: 0.96 });
  await expect(polishGuide.getByRole("figure")).toHaveAccessibleName(/^Połączenie Toadie/);
  await expect(polishGuide.getByRole("button", { name: "Dalej", exact: true })).toBeInViewport();
  await expect(polishGuide.getByRole("button", { name: "Dalej", exact: true })).toBeFocused();
  await test.info().attach("Toadie connections guide on mobile", {
    body: await page.screenshot(), contentType: "image/png",
  });
  await polishGuide.getByRole("button", { name: "Zakończ samouczek", exact: true }).click();
  await expect(polishGuide).toHaveCount(0);

  expect(writes).toEqual([]);
});
