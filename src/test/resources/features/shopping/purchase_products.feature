@shopping @stage:Shipped_Regression
Feature: Shopping cart and checkout on SauceDemo
  As a logged-in shopper
  I want to manage items in my cart and complete checkout
  So that I can accurately purchase products from the store

  Scenario: Shopper adds multiple products to the shopping cart
    Given Sarah is logged in as "a standard user"
    When she adds the following products to the shopping cart:
      | Sauce Labs Backpack   |
      | Sauce Labs Bike Light |
    Then she should see 2 items in the cart badge
    When she opens the shopping cart
    Then she should see "Sauce Labs Backpack" listed in the cart
    And she should see "Sauce Labs Bike Light" listed in the cart

  Scenario: Shopper removes products from the catalog and shopping cart
    Given Sarah is logged in as "a standard user"
    When she adds the following products to the shopping cart:
      | Sauce Labs Backpack               |
      | Sauce Labs Bolt T-Shirt           |
      | Test.allTheThings() T-Shirt (Red) |
    Then she should see 3 items in the cart badge
    When she removes "Sauce Labs Bolt T-Shirt" from the product catalog
    Then she should see 2 items in the cart badge
    When she opens the shopping cart
    And she removes "Sauce Labs Backpack" from the shopping cart
    Then she should not see "Sauce Labs Backpack" listed in the cart
    And she should see "Test.allTheThings() T-Shirt (Red)" listed in the cart
    When she removes "Test.allTheThings() T-Shirt (Red)" from the shopping cart
    Then she should see the shopping cart is empty

  @smoke @e2e
  Scenario: Shopper reviews order totals and completes an end-to-end purchase
    Given Sarah is logged in as "a standard user"
    When she adds the following products to the shopping cart:
      | Sauce Labs Backpack   |
      | Sauce Labs Bike Light |
    And she opens the shopping cart
    And she proceeds to checkout
    And she submits checkout details:
      | firstName | lastName | postalCode |
      | Sarah     | Connor   | 90210      |
    Then she should see an accurate order summary total
    When she confirms the order
    Then she should see the order confirmation "Thank you for your order!"

  Scenario: Shopper cancels checkout and keeps cart items intact
    Given Sarah is logged in as "a standard user"
    When she adds "Sauce Labs Backpack" to the shopping cart
    And she opens the shopping cart
    And she proceeds to checkout
    And she cancels checkout
    Then she should see "Sauce Labs Backpack" listed in the cart

  @negative
  Scenario Outline: Checkout requires mandatory customer information
    Given Sarah is logged in as "a standard user"
    When she adds "Sauce Labs Backpack" to the shopping cart
    And she opens the shopping cart
    And she proceeds to checkout
    And she submits checkout details with first name "<firstName>", last name "<lastName>", and postal code "<postalCode>"
    Then she should see the checkout error "<error>"

    Examples:
      | firstName | lastName | postalCode | error                        |
      |           | Connor   | 90210      | First Name is required       |
      | Sarah     |          | 90210      | Last Name is required        |
      | Sarah     | Connor   |            | Postal Code is required      |
