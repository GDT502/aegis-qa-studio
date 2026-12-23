@authentication @password @stage:Shipped_Regression
Feature: Password input security and validation on SauceDemo
  As a shopper
  I want to make sure the password works correctly
  So that my credentials are protected and validated reliably

  Scenario: Password input masks characters on the login page
    Given Colin is on the SauceDemo login page
    Then he should see the password input is masked

  @negative
  Scenario Outline: Password validation rejects missing or incorrect passwords
    Given Colin is on the SauceDemo login page
    When he attempts to log in with username "<username>" and password "<password>"
    Then he should see the login error "<error>"

    Examples:
      | username      | password       | error                              |
      | standard_user |                | Password is required               |
      | standard_user | wrong_password | Username and password do not match |
      | standard_user | SECRET_SAUCE   | Username and password do not match |
