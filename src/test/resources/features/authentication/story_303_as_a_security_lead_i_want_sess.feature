@STORY-303
@authentication @generated
Feature: STORY-303: As a security lead I want session timeout after inactivity
  As a shopper on SauceDemo
  I want authentication and password rules enforced reliably
  So that my account remains secure

  Scenario: Password field masks user input on login
    Given Colin is on the SauceDemo login page
    Then he should see the password input is masked

  @negative
  Scenario Outline: Invalid or missing passwords are rejected
    Given Colin is on the SauceDemo login page
    When he attempts to log in with username "<username>" and password "<password>"
    Then he should see the login error "<error>"

    Examples:
      | username      | password       | error                              |
      | standard_user |                | Password is required               |
      | standard_user | wrong_password | Username and password do not match |
      | standard_user | SECRET_SAUCE   | Username and password do not match |
