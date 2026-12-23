@authentication @password-policy
Feature: Password complexity, masking, confirmation, and security
  As a user managing my account credentials
  I want password complexity, masking, confirmation, and security rules enforced
  So that accounts are protected against weak or exposed passwords

  @automated @stage:Ready_in_QA
  Scenario: AC5 - Password field masks characters by default on login
    Given Colin is on the SauceDemo login page
    Then he should see the password input is masked

  @automated @negative @stage:Ready_in_QA
  Scenario: AC6 - Empty password submission is blocked with required error
    Given Colin is on the SauceDemo login page
    When he attempts to log in with username "standard_user" and password ""
    Then he should see the login error "Password is required"

  @automated @security @stage:Ready_in_QA
  Scenario: AC7 - Login page is served strictly over HTTPS
    Given Colin is on the SauceDemo login page
    Then he should be on an HTTPS page

  @pending @registration @negative @stage:In_Dev_Backlog
  Scenario Outline: AC1 & AC2 - Invalid password complexity rules block submission
    Given Colin is on the registration or password update form
    When he enters candidate password "<password>" and submits the password form
    Then the password form should reject submission with "<expected_error>"

    Examples:
      | rule                | password         | expected_error                          |
      | Too short (7 chars) | Ab1!xyz          | Minimum of 8 characters                 |
      | Missing uppercase   | password1!       | At least 1 uppercase letter             |
      | Missing lowercase   | PASSWORD1!       | At least 1 lowercase letter             |
      | Missing number      | Password!@#      | At least 1 number                       |
      | Missing special     | Password123      | At least 1 special character            |
      | Leading whitespace  |  Password1!      | No leading or trailing whitespace       |
      | Trailing whitespace | Password1!       | No leading or trailing whitespace       |

  @pending @registration @stage:In_Dev_Backlog
  Scenario: AC3 - Valid complex password is accepted
    Given Colin is on the registration or password update form
    When he enters candidate password "Str0ng!Pass2026" and submits the password form
    Then the password update should succeed

  @pending @registration @negative @stage:In_Dev_Backlog
  Scenario: AC4 - Mismatched confirmation password blocks submission
    Given Colin is on the registration or password update form
    When he enters candidate password "Str0ng!Pass2026" and confirm password "Str0ng!Pass2027"
    Then the password form should reject submission with "Passwords do not match"

  @pending @registration @stage:In_Dev_Backlog
  Scenario: AC5b - Password visibility toggle reveals and re-masks input
    Given Colin is on the registration or password update form
    When he toggles password visibility on and off
    Then the password field should switch between visible text and masked input
