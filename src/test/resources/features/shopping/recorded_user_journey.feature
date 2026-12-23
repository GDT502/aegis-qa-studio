@recorded @ready-for-qa
Feature: Recorded browser user journey
  Captured interactively via Aegis QA Click-to-Gherkin Recorder

  Scenario: Verify recorded user flow on www.saucedemo.com
    Given Sarah opens recorded URL "https://www.saucedemo.com/"
    When she types "standard_user" into recorded selector "[data-test='username']"
    When she types "secret_sauce" into recorded selector "[data-test='password']"
    When she clicks recorded selector "[data-test='login-button']"
    When she clicks recorded selector "[data-test='add-to-cart-sauce-labs-backpack']"
    When she clicks recorded selector "[data-test='shopping-cart-link']"
    Then the recorded browser URL should contain "/cart.html"
