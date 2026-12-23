@shopping @story:STORY-104 @STORY-104 @generated @stage:In_Dev_Backlog
Feature: Display Average Star Rating
  As a SauceDemo shopper
  I want all acceptance criteria verified end-to-end
  So that new features ship without regressions


  # === Authored by Elena (Functional BDD Analyst) ===
  @pending @stage:In_Dev_Backlog
  Scenario: AC1 - Display Average Star Rating
    Given Sarah is viewing a product detail page
    When the page finishes loading
    Then Sarah should see the average star rating and total review count.

  @pending @stage:In_Dev_Backlog
  Scenario: AC2 - Submit a New Product Review
    Given Sarah is viewing a product detail page
    When Sarah enters a rating and review comment and click Submit Review
    Then my review appears in the reviews list.

  # === Authored by Marcus (Security & Adversarial Analyst) ===
  @automated @security @stage:Ready_in_QA
  Scenario: Storefront enforces HTTPS transport security
    Given Colin is on the SauceDemo login page
    Then he should be on an HTTPS page

  @pending @stage:In_Dev_Backlog @security @negative
  Scenario: Unauthenticated user cannot access protected sprint workflow directly
    Given an unauthenticated visitor opens the protected feature URL directly
    Then access should be denied and redirected to the login page
