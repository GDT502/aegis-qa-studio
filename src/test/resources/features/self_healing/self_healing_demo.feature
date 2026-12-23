@self-healing @stage:Self_Healing_Demo
Feature: Self-healing locator recovery on SauceDemo
  As a test automation engineer
  I want broken UI locators to recover automatically and report the fix
  So that minor DOM changes do not break test pipelines while still surfacing locator debt

  Scenario: Fallback locator heals a stale checkout selector
    Given Sarah is logged in as "a standard user"
    When she adds "Sauce Labs Backpack" to the shopping cart
    And she opens the shopping cart
    And she proceeds to checkout using a stale locator with fallback
    And she submits checkout details:
      | firstName | lastName | postalCode |
      | Sarah     | Connor   | 90210      |
    Then she should see an accurate order summary total
    And she should see a self-healing event recorded for "checkout button"

  Scenario: Dynamic healer recovers a renamed finish button with no fallback locators
    Given Sarah is logged in as "a standard user"
    When she adds "Sauce Labs Backpack" to the shopping cart
    And she opens the shopping cart
    And she proceeds to checkout
    And she submits checkout details:
      | firstName | lastName | postalCode |
      | Sarah     | Connor   | 90210      |
    And she confirms the order using a completely broken locator
    Then she should see the order confirmation "Thank you for your order!"
    And she should see a self-healing event recorded for "finish order button"
