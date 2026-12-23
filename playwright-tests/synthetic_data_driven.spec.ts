import { test, expect } from '@playwright/test';
import { loadSyntheticEcommerceFixture, loginAsStandardUser } from './helpers/saucedemo';

const fixture = loadSyntheticEcommerceFixture();

test.describe('Synthetic Test Data-Driven Checkout (Aegis Test Data Graph)', () => {
  for (const customer of fixture.validCustomers) {
    test(`completes checkout with synthetic persona ${customer.firstName} ${customer.lastName} (${customer.postalCode})`, async ({ page }) => {
      await loginAsStandardUser(page);
      await page.locator("[data-test='add-to-cart-sauce-labs-backpack']").click();
      await page.locator("[data-test='shopping-cart-link']").click();
      await page.locator("[data-test='checkout']").click();

      await page.locator("[data-test='firstName']").fill(customer.firstName);
      await page.locator("[data-test='lastName']").fill(customer.lastName);
      await page.locator("[data-test='postalCode']").fill(customer.postalCode);
      await page.locator("[data-test='continue']").click();
      await page.locator("[data-test='finish']").click();

      await expect(page.locator("[data-test='complete-header']")).toHaveText('Thank you for your order!');
    });
  }

  for (const fuzz of fixture.fuzzCustomers) {
    test(`rejects synthetic fuzz persona ${fuzz.firstName} with empty postal code`, async ({ page }) => {
      await loginAsStandardUser(page);
      await page.locator("[data-test='add-to-cart-sauce-labs-backpack']").click();
      await page.locator("[data-test='shopping-cart-link']").click();
      await page.locator("[data-test='checkout']").click();

      await page.locator("[data-test='firstName']").fill(fuzz.firstName);
      await page.locator("[data-test='lastName']").fill(fuzz.lastName);
      await page.locator("[data-test='postalCode']").fill(fuzz.postalCode);
      await page.locator("[data-test='continue']").click();

      await expect(page.locator("[data-test='error']")).toContainText('Postal Code is required');
    });
  }
});
