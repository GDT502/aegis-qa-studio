import { Page, expect } from '@playwright/test';
import * as fs from 'fs';
import * as path from 'path';

export interface SyntheticCustomer {
  firstName: string;
  lastName: string;
  postalCode: string;
  username?: string;
  password?: string;
}

export async function loginAs(
  page: Page,
  username: string = 'standard_user',
  password: string = 'secret_sauce'
): Promise<void> {
  await page.goto('/');
  await page.locator("[data-test='username']").fill(username);
  await page.locator("[data-test='password']").fill(password);
  await page.locator("[data-test='login-button']").click();
}

export async function loginAsStandardUser(page: Page): Promise<void> {
  await loginAs(page, 'standard_user', 'secret_sauce');
  await expect(page).toHaveURL(/inventory\.html/);
}

export function parseDollarAmount(raw: string | null): number {
  if (!raw) return 0;
  const match = raw.match(/(\d+(?:\.\d+)?)/);
  return match ? parseFloat(match[1]) : 0;
}

export function loadSyntheticEcommerceFixture(): {
  validCustomers: SyntheticCustomer[];
  fuzzCustomers: SyntheticCustomer[];
} {
  const fallback = {
    validCustomers: [
      { firstName: 'Sarah', lastName: 'Connor', postalCode: '90210' },
      { firstName: 'Elena', lastName: 'Vance', postalCode: '10001' }
    ],
    fuzzCustomers: [
      { firstName: 'Fuzz', lastName: 'User', postalCode: '' }
    ]
  };

  const fixturePath = path.resolve(process.cwd(), 'src/test/resources/testdata/ecommerce_fixture.json');
  if (!fs.existsSync(fixturePath)) {
    return fallback;
  }

  try {
    const raw = JSON.parse(fs.readFileSync(fixturePath, 'utf-8'));
    const validCustomers: SyntheticCustomer[] = [];
    const fuzzCustomers: SyntheticCustomer[] = [];
    if (Array.isArray(raw.records)) {
      for (const rec of raw.records) {
        if (!rec || typeof rec !== 'object') continue;
        const isFuzz = String(rec.type || '').toLowerCase().includes('boundary')
          || String(rec.lastName || '').includes('<script');
        if (!isFuzz && rec.firstName && rec.postalCode) {
          validCustomers.push({
            firstName: String(rec.firstName),
            lastName: String(rec.lastName || 'Shopper'),
            postalCode: String(rec.postalCode)
          });
        } else if (rec.postalCode === '') {
          fuzzCustomers.push({
            firstName: String(rec.firstName || 'Edge'),
            lastName: String(rec.lastName || 'Case'),
            postalCode: ''
          });
        }
      }
    }
    const nodes = Array.isArray(raw.nodes) ? raw.nodes : [];
    for (const node of nodes) {
      const attrs = node.attributes || {};
      if (node.kind === 'PERSONA' && attrs.firstName && attrs.postalCode) {
        validCustomers.push({
          firstName: String(attrs.firstName),
          lastName: String(attrs.lastName || 'Shopper'),
          postalCode: String(attrs.postalCode)
        });
      } else if (node.kind === 'FUZZ' && attrs.postalCode === '') {
        fuzzCustomers.push({
          firstName: String(attrs.firstName || 'Edge'),
          lastName: String(attrs.lastName || 'Case'),
          postalCode: ''
        });
      }
    }
    return {
      validCustomers: validCustomers.length ? validCustomers.slice(0, 2) : fallback.validCustomers,
      fuzzCustomers: fuzzCustomers.length ? fuzzCustomers.slice(0, 1) : fallback.fuzzCustomers
    };
  } catch {
    return fallback;
  }
}
