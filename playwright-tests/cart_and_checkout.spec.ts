import { test, expect } from '@playwright/test';
import { loginAsStandardUser, parseDollarAmount } from './helpers/saucedemo';

test.describe('Shopping Cart & End-to-End Checkout (SauceDemo)', () => {
  test.beforeEach(async ({ page }) => {
    await loginAsStandardUser(page);
  });

  test('single-item checkout verifies subtotal, 8% tax, total and confirmation', async ({ page }) => {
    await page.locator("[data-test='add-to-cart-sauce-labs-backpack']").click();
    await page.locator("[data-test='shopping-cart-link']").click();
    await expect(page.locator("[data-test='inventory-item']")).toHaveCount(1);

    await page.locator("[data-test='checkout']").click();
    await page.locator("[data-test='firstName']").fill('Sarah');
    await page.locator("[data-test='lastName']").fill('Connor');
    await page.locator("[data-test='postalCode']").fill('90210');
    await page.locator("[data-test='continue']").click();

    const subtotal = parseDollarAmount(await page.locator("[data-test='subtotal-label']").textContent());
    const tax = parseDollarAmount(await page.locator("[data-test='tax-label']").textContent());
    const total = parseDollarAmount(await page.locator("[data-test='total-label']").textContent());

    expect(subtotal).toBeCloseTo(29.99, 2);
    expect(tax).toBeCloseTo(2.40, 2);
    expect(total).toBeCloseTo(subtotal + tax, 2);

    await page.locator("[data-test='finish']").click();
    await expect(page.locator("[data-test='complete-header']")).toHaveText('Thank you for your order!');
  });

  test('multi-item checkout accurately sums 3 items plus tax', async ({ page }) => {
    await page.locator("[data-test='add-to-cart-sauce-labs-backpack']").click();
    await page.locator("[data-test='add-to-cart-sauce-labs-bike-light']").click();
    await page.locator("[data-test='add-to-cart-sauce-labs-bolt-t-shirt']").click();
    await expect(page.locator("[data-test='shopping-cart-badge']")).toHaveText('3');

    await page.locator("[data-test='shopping-cart-link']").click();
    await expect(page.locator("[data-test='inventory-item']")).toHaveCount(3);
    await page.locator("[data-test='checkout']").click();

    await page.locator("[data-test='firstName']").fill('Alex');
    await page.locator("[data-test='lastName']").fill('Mercer');
    await page.locator("[data-test='postalCode']").fill('10001');
    await page.locator("[data-test='continue']").click();

    const subtotal = parseDollarAmount(await page.locator("[data-test='subtotal-label']").textContent());
    const tax = parseDollarAmount(await page.locator("[data-test='tax-label']").textContent());
    const total = parseDollarAmount(await page.locator("[data-test='total-label']").textContent());

    expect(subtotal).toBeCloseTo(29.99 + 9.99 + 15.99, 2);
    expect(total).toBeCloseTo(subtotal + tax, 2);

    await page.locator("[data-test='finish']").click();
    await expect(page.locator("[data-test='complete-header']")).toHaveText('Thank you for your order!');
  });

  test('removing an item from the cart updates badge and empties cart', async ({ page }) => {
    await page.locator("[data-test='add-to-cart-sauce-labs-onesie']").click();
    await page.locator("[data-test='shopping-cart-link']").click();
    await page.locator("[data-test='remove-sauce-labs-onesie']").click();

    await expect(page.locator("[data-test='inventory-item']")).toHaveCount(0);
    await expect(page.locator("[data-test='shopping-cart-badge']")).toHaveCount(0);
  });

  test('checkout rejects missing first name', async ({ page }) => {
    await page.locator("[data-test='add-to-cart-sauce-labs-backpack']").click();
    await page.locator("[data-test='shopping-cart-link']").click();
    await page.locator("[data-test='checkout']").click();
    await page.locator("[data-test='lastName']").fill('Connor');
    await page.locator("[data-test='postalCode']").fill('90210');
    await page.locator("[data-test='continue']").click();

    await expect(page.locator("[data-test='error']")).toContainText('First Name is required');
  });

  test('checkout rejects missing last name', async ({ page }) => {
    await page.locator("[data-test='add-to-cart-sauce-labs-backpack']").click();
    await page.locator("[data-test='shopping-cart-link']").click();
    await page.locator("[data-test='checkout']").click();
    await page.locator("[data-test='firstName']").fill('Sarah');
    await page.locator("[data-test='postalCode']").fill('90210');
    await page.locator("[data-test='continue']").click();

    await expect(page.locator("[data-test='error']")).toContainText('Last Name is required');
  });

  test('checkout rejects missing postal code', async ({ page }) => {
    await page.locator("[data-test='add-to-cart-sauce-labs-backpack']").click();
    await page.locator("[data-test='shopping-cart-link']").click();
    await page.locator("[data-test='checkout']").click();
    await page.locator("[data-test='firstName']").fill('Sarah');
    await page.locator("[data-test='lastName']").fill('Connor');
    await page.locator("[data-test='continue']").click();

    await expect(page.locator("[data-test='error']")).toContainText('Postal Code is required');
  });

  test('cancelling checkout overview returns to catalog with cart intact', async ({ page }) => {
    await page.locator("[data-test='add-to-cart-sauce-labs-backpack']").click();
    await page.locator("[data-test='shopping-cart-link']").click();
    await page.locator("[data-test='checkout']").click();
    await page.locator("[data-test='firstName']").fill('Sarah');
    await page.locator("[data-test='lastName']").fill('Connor');
    await page.locator("[data-test='postalCode']").fill('90210');
    await page.locator("[data-test='continue']").click();

    await page.locator("[data-test='cancel']").click();
    await expect(page).toHaveURL(/inventory\.html/);
    await expect(page.locator("[data-test='shopping-cart-badge']")).toHaveText('1');
  });
});
