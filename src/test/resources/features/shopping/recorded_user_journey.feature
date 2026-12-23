@recorded @ready-for-qa
Feature: Recorded browser user journey
  Captured interactively via Aegis QA Click-to-Gherkin Recorder

  Scenario: Verify recorded user flow on www.saucedemo.com
    Given Sarah navigates to "https://www.saucedemo.com/"
    When she enters "standard_user" into "Username"
    When she enters "secret_sauce" into "Password"
    When she clicks "login-button"
    When she clicks "Dismiss error"
    Then the page URL should contain "www.saucedemo.com/"
