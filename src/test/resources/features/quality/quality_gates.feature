@quality @stage:Ready_in_QA
Feature: Automated WCAG Accessibility and Visual Regression Quality Gates
  As a Quality Engineer
  I want automated accessibility and visual layout checks on core storefront pages
  So that accessibility regressions and broken layouts are caught before release

  @accessibility @automated
  Scenario: Login page passes WCAG critical accessibility checks
    Given Colin is on the SauceDemo login page
    Then he should find zero critical WCAG accessibility violations on the "login" page

  @accessibility @automated
  Scenario: Product catalog passes WCAG critical accessibility checks
    Given Sarah is logged in as "a standard user"
    Then she should find zero critical WCAG accessibility violations on the "inventory" page

  @visual @automated
  Scenario: Login page matches its visual regression baseline
    Given Colin is on the SauceDemo login page
    Then the "login_page" page layout should match its visual baseline within 3.0 percent
