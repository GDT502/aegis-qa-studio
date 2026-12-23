import { test, expect } from '@playwright/test';
import { loginAsStandardUser } from './helpers/saucedemo';

test.describe('Product Detail Page (SauceDemo)', () => {
  test.beforeEach(async ({ page }) => {
    await loginAsStandardUser(page);
  });

  test('opens product detail page with matching name, price and description', async ({ page }) => {
    await page.getByText('Sauce Labs Backpack', { exact: true }).click();
    await expect(page).toHaveURL(/inventory-item\.html/);
    await expect(page.locator("[data-test='inventory-item-name']")).toHaveText('Sauce Labs Backpack');
    await expect(page.locator("[data-test='inventory-item-price']")).toHaveText('$29.99');
    await expect(page.locator("[data-test='inventory-item-desc']")).not.toBeEmpty();
  });

  test('adds and removes product directly from product detail page', async ({ page }) => {
    await page.getByText('Sauce Labs Fleece Jacket', { exact: true }).click();
    await page.locator("[data-test='add-to-cart']").click();
    await expect(page.locator("[data-test='shopping-cart-badge']")).toHaveText('1');
    await expect(page.locator("[data-test='remove']")).toBeVisible();

    await page.locator("[data-test='remove']").click();
    await expect(page.locator("[data-test='shopping-cart-badge']")).toHaveCount(0);
    await expect(page.locator("[data-test='add-to-cart']")).toBeVisible();
  });

  test('navigates back to products catalog preserving cart badge count', async ({ page }) => {
    await page.locator("[data-test='add-to-cart-sauce-labs-bike-light']").click();
    await expect(page.locator("[data-test='shopping-cart-badge']")).toHaveText('1');

    await page.getByText('Sauce Labs Backpack', { exact: true }).click();
    await page.locator("[data-test='back-to-products']").click();

    await expect(page.locator("[data-test='title']")).toHaveText('Products');
    await expect(page.locator("[data-test='shopping-cart-badge']")).toHaveText('1');
  });
});
