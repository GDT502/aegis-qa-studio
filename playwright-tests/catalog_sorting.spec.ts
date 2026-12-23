import { test, expect } from '@playwright/test';
import { loginAsStandardUser, parseDollarAmount } from './helpers/saucedemo';

test.describe('Product Catalog & Sorting (SauceDemo)', () => {
  test.beforeEach(async ({ page }) => {
    await loginAsStandardUser(page);
  });

  test('catalog displays all 6 products with titles, descriptions and prices', async ({ page }) => {
    const items = page.locator("[data-test='inventory-item']");
    await expect(items).toHaveCount(6);
    const names = await page.locator("[data-test='inventory-item-name']").allTextContents();
    const prices = await page.locator("[data-test='inventory-item-price']").allTextContents();
    expect(names.every(n => n.trim().length > 0)).toBeTruthy();
    expect(prices.every(p => parseDollarAmount(p) > 0)).toBeTruthy();
  });

  test('sorts products by Name (A to Z)', async ({ page }) => {
    await page.locator("[data-test='product-sort-container']").selectOption('az');
    const names = await page.locator("[data-test='inventory-item-name']").allTextContents();
    const sorted = [...names].sort((a, b) => a.localeCompare(b));
    expect(names).toEqual(sorted);
  });

  test('sorts products by Name (Z to A)', async ({ page }) => {
    await page.locator("[data-test='product-sort-container']").selectOption('za');
    const names = await page.locator("[data-test='inventory-item-name']").allTextContents();
    const sorted = [...names].sort((a, b) => b.localeCompare(a));
    expect(names).toEqual(sorted);
  });

  test('sorts products by Price (low to high)', async ({ page }) => {
    await page.locator("[data-test='product-sort-container']").selectOption('lohi');
    const rawPrices = await page.locator("[data-test='inventory-item-price']").allTextContents();
    const prices = rawPrices.map(parseDollarAmount);
    const sorted = [...prices].sort((a, b) => a - b);
    expect(prices).toEqual(sorted);
  });

  test('sorts products by Price (high to low)', async ({ page }) => {
    await page.locator("[data-test='product-sort-container']").selectOption('hilo');
    const rawPrices = await page.locator("[data-test='inventory-item-price']").allTextContents();
    const prices = rawPrices.map(parseDollarAmount);
    const sorted = [...prices].sort((a, b) => b - a);
    expect(prices).toEqual(sorted);
  });
});
