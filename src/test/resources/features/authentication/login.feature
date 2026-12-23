@authentication @stage:Shipped_Regression
Feature: User authentication on SauceDemo
  As a shopper
  I want to log in and out of the store securely
  So that I can browse products and manage my session

  @smoke
  Scenario: Standard user logs in successfully
    Given Colin is on the SauceDemo login page
    When he logs in as "a standard user"
    Then he should see the product catalog

  Scenario: Standard user logs out of the store
    Given Colin is logged in as "a standard user"
    When he logs out
    Then he should be returned to the login page

  Scenario: Locked-out user cannot access the store
    Given Colin is on the SauceDemo login page
    When he logs in as "a locked-out user"
    Then he should see the login error "Sorry, this user has been locked out."

  @negative
  Scenario Outline: Invalid or incomplete credentials display an authentication error
    Given Colin is on the SauceDemo login page
    When he attempts to log in with username "<username>" and password "<password>"
    Then he should see the login error "<error>"

    Examples:
      | username      | password       | error                                   |
      |               | any_password   | Username is required                    |
      | standard_user |                | Password is required                    |
      | invalid_user  | wrong_password | Username and password do not match      |
