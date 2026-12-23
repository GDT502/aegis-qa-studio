import { defineConfig } from '@playwright/test';

export default defineConfig({
  testDir: './playwright-tests',
  timeout: 30000,
  fullyParallel: true,
  reporter: [
    ['list'],
    ['junit', { outputFile: 'target/universal-reports/playwright-junit.xml' }]
  ],
  use: {
    baseURL: process.env.BASE_URL || 'https://www.saucedemo.com',
    headless: true,
    screenshot: 'only-on-failure'
  },
  projects: [
    {
      name: 'firefox',
      use: { browserName: 'firefox' }
    }
  ]
});
