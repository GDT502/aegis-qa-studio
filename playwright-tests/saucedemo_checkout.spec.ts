import { test, expect } from '@playwright/test';

test.describe('SauceDemo Checkout & Authentication (TypeScript Playwright)', () => {
  test('standard user adds Sauce Labs Backpack and completes checkout', async ({ page }) => {
    await page.goto('/');
    await page.locator("[data-test='username']").fill('standard_user');
    await page.locator("[data-test='password']").fill('secret_sauce');
    await page.locator("[data-test='login-button']").click();

    await expect(page).toHaveURL(/inventory\.html/);
    await page.locator("[data-test='add-to-cart-sauce-labs-backpack']").click();
    await page.locator("[data-test='shopping-cart-link']").click();
    await page.locator("[data-test='checkout']").click();

    await page.locator("[data-test='firstName']").fill('Sarah');
    await page.locator("[data-test='lastName']").fill('Connor');
    await page.locator("[data-test='postalCode']").fill('90210');
    await page.locator("[data-test='continue']").click();
    await page.locator("[data-test='finish']").click();

    await expect(page.locator("[data-test='complete-header']")).toHaveText('Thank you for your order!');
  });

  test('locked-out user receives explicit error message', async ({ page }) => {
    await page.goto('/');
    await page.locator("[data-test='username']").fill('locked_out_user');
    await page.locator("[data-test='password']").fill('secret_sauce');
    await page.locator("[data-test='login-button']").click();

    await expect(page.locator("[data-test='error']")).toContainText('locked out');
  });
});
