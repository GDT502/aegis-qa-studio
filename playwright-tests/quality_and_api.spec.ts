import { test, expect } from '@playwright/test';
import { loginAsStandardUser } from './helpers/saucedemo';

test.describe('Quality Gates, Responsive Mobile & Storefront API (SauceDemo)', () => {
  test('storefront root responds HTTP 200 within 2000ms SLA', async ({ request }) => {
    const start = Date.now();
    const res = await request.get('/');
    const elapsedMs = Date.now() - start;

    expect(res.status()).toBe(200);
    expect(elapsedMs).toBeLessThan(2000);
    expect(await res.text()).toContain('Swag Labs');
  });

  test('storefront web manifest responds HTTP 200', async ({ request }) => {
    const res = await request.get('/manifest.json');
    expect(res.status()).toBe(200);
  });

  test('catalog images have alt attributes and page has valid title (WCAG check)', async ({ page }) => {
    await loginAsStandardUser(page);
    await expect(page).toHaveTitle(/Swag Labs/i);

    const missingAlts = await page.evaluate(() => {
      const imgs = Array.from(document.querySelectorAll('img'));
      return imgs.filter(img => !img.getAttribute('alt') || !img.getAttribute('alt')!.trim()).length;
    });
    expect(missingAlts).toBe(0);
  });

  test('mobile viewport (390x844) renders catalog without horizontal overflow', async ({ page }) => {
    await page.setViewportSize({ width: 390, height: 844 });
    await loginAsStandardUser(page);

    const overflow = await page.evaluate(() => document.documentElement.scrollWidth > window.innerWidth + 2);
    expect(overflow).toBeFalsy();
  });
});
