# Native Karate API DSL Feature — Executable directly inside Aegis QA Studio
Feature: SauceDemo Storefront & Asset API Health

  Background:
    * url 'https://www.saucedemo.com'
    * header Accept = 'text/html,application/json,*/*'

  Scenario: Storefront root responds with HTTP 200 within SLA
    Given path '/'
    When method GET
    Then status 200
    And assert responseTime < 3000
    And match response contains 'Swag Labs'

  Scenario: Manifest asset endpoint responds cleanly
    Given path '/manifest.json'
    When method GET
    Then status 200
    And assert responseTime < 3000
