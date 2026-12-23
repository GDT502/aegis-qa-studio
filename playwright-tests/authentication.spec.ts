import { test, expect } from '@playwright/test';
import { loginAs, loginAsStandardUser } from './helpers/saucedemo';

test.describe('Authentication & Session Security (SauceDemo)', () => {
  test('standard user logs in and views the product catalog', async ({ page }) => {
    await loginAsStandardUser(page);
    await expect(page.locator("[data-test='title']")).toHaveText('Products');
    await expect(page.locator("[data-test='inventory-item']")).toHaveCount(6);
  });

  test('standard user logs out cleanly and returns to login page', async ({ page }) => {
    await loginAsStandardUser(page);
    await page.locator('#react-burger-menu-btn').click();
    await page.locator("[data-test='logout-sidebar-link']").click();
    await expect(page.locator("[data-test='login-button']")).toBeVisible();
  });

  test('locked-out user receives explicit locked-out error', async ({ page }) => {
    await loginAs(page, 'locked_out_user', 'secret_sauce');
    await expect(page.locator("[data-test='error']")).toContainText(
      'Sorry, this user has been locked out.'
    );
  });

  test('empty username is rejected with Username is required', async ({ page }) => {
    await loginAs(page, '', 'secret_sauce');
    await expect(page.locator("[data-test='error']")).toContainText('Username is required');
  });

  test('empty password is rejected with Password is required', async ({ page }) => {
    await loginAs(page, 'standard_user', '');
    await expect(page.locator("[data-test='error']")).toContainText('Password is required');
  });

  test('invalid credentials show mismatch error', async ({ page }) => {
    await loginAs(page, 'standard_user', 'wrong_password');
    await expect(page.locator("[data-test='error']")).toContainText(
      'Username and password do not match'
    );
  });

  test('password input is masked and login page is served over HTTPS', async ({ page }) => {
    await page.goto('/');
    expect(page.url().startsWith('https://')).toBeTruthy();
    await expect(page.locator("[data-test='password']")).toHaveAttribute('type', 'password');
  });

  test('unauthenticated direct access to inventory and cart is blocked', async ({ page }) => {
    await page.goto('/inventory.html');
    await expect(page.locator("[data-test='error']")).toContainText(
      "You can only access '/inventory.html' when you are logged in."
    );

    await page.goto('/cart.html');
    await expect(page.locator("[data-test='error']")).toContainText(
      "You can only access '/cart.html' when you are logged in."
    );
  });
});
