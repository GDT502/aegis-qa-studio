@shopping @catalog @generated @stage:Shipped_Regression
Feature: User Story
  As a shopper on SauceDemo
  I want product sorting to behave accurately
  So that I can compare items reliably

  Scenario Outline: Catalog sorts items accurately
    Given Sarah is logged in as "a standard user"
    When she sorts the products by "<order>"
    Then she should see products ordered by "<order>"

    Examples:
      | order               |
      | Name (A to Z)       |
      | Price (low to high) |
      | Price (high to low) |
