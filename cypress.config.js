module.exports = {
  e2e: {
    baseUrl: process.env.BASE_URL || 'https://www.saucedemo.com',
    specPattern: ['cypress/e2e/**/*.cy.js', 'target/aegis-generated/cypress-js/**/*.cy.js'],
    supportFile: false,
    video: false,
    screenshotOnRunFailure: true
  },
  reporter: 'mocha-junit-reporter',
  reporterOptions: {
    mochaFile: 'target/universal-reports/cypress-junit.xml',
    toConsole: true
  }
};
