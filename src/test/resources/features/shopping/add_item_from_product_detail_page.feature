@shopping @story:STORY-104 @STORY-104 @automated @stage:Ready_in_QA
Feature: Add item from product detail page
  As a SauceDemo shopper
  I want all acceptance criteria verified end-to-end
  So that new features ship without regressions

  @automated
  Scenario: AC1 - Add item from product detail page
    Given Sarah is viewing a product detail page
    When Sarah clicks the add-to-cart button
    Then Sarah should see the remove button visible

  @automated
  Scenario: AC2 - Return back to products catalog
    Given Sarah is viewing a product detail page
    When Sarah clicks the back-to-products button
    Then Sarah should see the product catalog
