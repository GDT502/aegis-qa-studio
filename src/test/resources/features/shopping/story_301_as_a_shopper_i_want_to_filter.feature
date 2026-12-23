@STORY-301
@shopping @generated
Feature: STORY-301: As a shopper I want to filter products by price under $20
  As a shopper on SauceDemo
  I want cart and checkout flows to stay accurate
  So that orders complete without errors

  @smoke
  Scenario: Shopper completes checkout with accurate totals
    Given Sarah is logged in as "a standard user"
    When she adds "Sauce Labs Backpack" to the shopping cart
    And she opens the shopping cart
    And she proceeds to checkout
    And she submits checkout details:
      | firstName | lastName | postalCode |
      | Sarah     | Connor   | 90210      |
    Then she should see an accurate order summary total
    When she confirms the order
    Then she should see the order confirmation "Thank you for your order!"

  @negative
  Scenario: Checkout rejects blank postal code
    Given Sarah is logged in as "a standard user"
    When she adds "Sauce Labs Backpack" to the shopping cart
    And she opens the shopping cart
    And she proceeds to checkout
    And she submits checkout details with first name "Sarah", last name "Connor", and postal code ""
    Then she should see the checkout error "Postal Code is required"
