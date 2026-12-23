import { defineConfig } from '@playwright/test';

export default defineConfig({
  testDir: './playwright-tests',
  timeout: 30000,
  fullyParallel: true,
  workers: 4,
  retries: 1,
  reporter: [
    ['list'],
    ['junit', { outputFile: 'target/universal-reports/playwright-junit.xml' }],
    ['html', { outputFolder: 'target/playwright-html-report', open: 'never' }]
  ],
  use: {
    baseURL: process.env.BASE_URL || 'https://www.saucedemo.com',
    headless: true,
    screenshot: 'only-on-failure',
    trace: 'retain-on-failure'
  },
  projects: [
    {
      name: 'firefox',
      use: { browserName: 'firefox' }
    }
  ]
});
