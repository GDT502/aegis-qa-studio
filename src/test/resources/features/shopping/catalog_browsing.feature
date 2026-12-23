@shopping @catalog @stage:Shipped_Regression
Feature: Product catalog browsing and sorting on SauceDemo
  As a logged-in shopper
  I want to sort products by name and price
  So that I can quickly find items matching my preferences

  Scenario Outline: Shopper sorts the product catalog
    Given Sarah is logged in as "a standard user"
    When she sorts the products by "<sort_order>"
    Then she should see products ordered by "<sort_order>"

    Examples:
      | sort_order          |
      | Name (Z to A)       |
      | Price (low to high) |
      | Price (high to low) |
