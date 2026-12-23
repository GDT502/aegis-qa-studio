@shopping @generated @stage:Ready_in_QA
Feature: Open Product Detail Page
  As a SauceDemo shopper
  I want all acceptance criteria verified end-to-end
  So that new features ship without regressions

  Scenario: AC1 - Open Product Detail Page
    Given Sarah is logged in on the product catalog page
    When Sarah clicks on a product name (e.g., "Sauce Labs Backpack")
    Then Sarah is taken to the product detail page displaying the product's title, description, and price ($29.99).

  Scenario: AC2 - Add to Cart from Detail Page
    Given Sarah is viewing a product detail page
    When Sarah clicks the "Add to cart" button
    Then the button changes to "Remove" and the shopping cart badge count increments by 1.

  Scenario: AC3 - Remove from Cart on Detail Page
    Given Sarah has added a product to my cart from its detail page
    When Sarah clicks the "Remove" button on the detail page
    Then the button changes back to "Add to cart" and the cart badge updates accordingly.

  Scenario: AC4 - Navigate Back to Product Catalog
    Given Sarah is on a product detail page
    When Sarah clicks "Back to products"
    Then Sarah is returned to the main "Products" catalog page with my cart state preserved.

  @pending @stage:In_Dev_Backlog
  Scenario: AC5 - Customer Reviews & Star Ratings (Upcoming Agile Feature)
    Given Sarah is on a product detail page
    When Sarah scrolls to the reviews section
    Then Sarah should see the average star rating and customer reviews for that product.
