@testdata @stage:Ready_in_QA
Feature: Synthetic Data-Driven Storefront Verification
  As a Test Analyst
  I want automated scenarios to consume live generated JSON test data fixtures
  So that every synthesized customer, order, and fuzz payload is executed against the real app

  @ecommerce-data @automated
  Scenario: Shopper completes live checkout using synthesized ecommerce test data
    Given Sarah is logged in as "a standard user"
    When she completes checkout using the latest synthesized ecommerce test data
    Then she should see the order confirmation "Thank you for your order!"

  @auth-data @automated @negative
  Scenario: Login rejects synthesized fuzz and negative accounts from auth test data
    Given Colin is on the SauceDemo login page
    When he tests synthesized negative and fuzz accounts from the latest auth fixture
    Then he should be returned to the login page
