@api @microservices
Feature: SauceDemo API and microservice verification
  As a Developer
  I want automated checks against the SauceDemo APIs and microservices
  So that I can verify service health, contracts, auth, resilience, and latency before release


  # === Authored by Alex (Analyst 1) (Full-Stack Test Analyst) ===
  @automated @smoke
  Scenario: AC1 & AC7 - Storefront endpoint responds with HTTP 200 within baseline latency
    When the API client sends a GET request to the base storefront URL
    Then the API should respond with HTTP 200 within 2000 ms

  @pending @api
  Scenario Outline: AC1 - Core microservices report healthy readiness payloads
    Given the "<service>" microservice base URL is configured
    When the API client requests GET "/health" on "<service>"
    Then the service should return HTTP 200 with a healthy dependency payload

    Examples:
      | service   |
      | auth      |
      | inventory |
      | cart      |
      | checkout  |

  @pending @api @security
  Scenario Outline: AC2 - Auth API enforces valid tokens and rejects unauthorized access
    Given the "auth" microservice base URL is configured
    When the API client calls POST "/login" with "<account_case>"
    Then the API should respond with HTTP <status> and standardized auth payload

    Examples:
      | account_case         | status |
      | valid standard_user  | 200    |
      | locked_out_user      | 403    |
      | invalid credentials  | 401    |
      | missing bearer token | 401    |

  @pending @api @contract
  Scenario Outline: AC3 - Microservice responses conform to OpenAPI JSON schema contracts
    Given the "<service>" microservice base URL is configured
    When the API client requests "<method>" "<path>" on "<service>"
    Then the response Content-Type should be "application/json" and match the OpenAPI schema

    Examples:
      | service   | method | path      |
      | inventory | GET    | /products |
      | cart      | POST   | /cart     |
      | checkout  | POST   | /orders   |

  @pending @api @e2e
  Scenario: AC4 - Authenticated CRUD flow persists cart and checkout totals consistently
    Given an authenticated API session for "standard_user"
    When the API client fetches inventory, updates cart items, and submits an order
    Then create, read, update, and delete operations should return 200, 201, or 204 consistently

  @pending @api @resilience
  Scenario: AC5 - Upstream checkout degrades gracefully when a downstream dependency fails
    Given a downstream payment or inventory service returns HTTP 503
    When the API client submits a checkout order
    Then the upstream service should return HTTP 502, 503, or 504 with zero orphaned charges

  @pending @api @negative
  Scenario Outline: AC6 - Invalid API payloads return 400 or 404 and never 500
    Given the "<service>" microservice base URL is configured
    When the API client sends invalid input "<invalid_case>" to "<service>"
    Then the API should return HTTP <status> with a structured error code

    Examples:
      | service   | invalid_case       | status |
      | cart      | malformed JSON     | 400    |
      | cart      | negative quantity  | 400    |
      | inventory | nonexistent itemId | 404    |

  @pending @api @performance
  Scenario: AC7 & AC8 - Baseline API calls meet p95 latency SLAs and emit CI telemetry
    Given the "inventory" microservice base URL is configured
    When the API client executes baseline read requests with correlation IDs
    Then p95 latency should stay under 300 ms with zero unexpected 5xx responses

  # === Authored by Sam (Analyst 2) (Full-Stack Test Analyst (Elastic Jump-In)) ===
  @automated @smoke
  Scenario: AC1 & AC7 - Storefront endpoint responds with HTTP 200 within baseline latency
    When the API client sends a GET request to the base storefront URL
    Then the API should respond with HTTP 200 within 2000 ms

  @pending @api
  Scenario Outline: AC1 - Core microservices report healthy readiness payloads
    Given the "<service>" microservice base URL is configured
    When the API client requests GET "/health" on "<service>"
    Then the service should return HTTP 200 with a healthy dependency payload

    Examples:
      | service   |
      | auth      |
      | inventory |
      | cart      |
      | checkout  |

  @pending @api @security
  Scenario Outline: AC2 - Auth API enforces valid tokens and rejects unauthorized access
    Given the "auth" microservice base URL is configured
    When the API client calls POST "/login" with "<account_case>"
    Then the API should respond with HTTP <status> and standardized auth payload

    Examples:
      | account_case         | status |
      | valid standard_user  | 200    |
      | locked_out_user      | 403    |
      | invalid credentials  | 401    |
      | missing bearer token | 401    |

  @pending @api @contract
  Scenario Outline: AC3 - Microservice responses conform to OpenAPI JSON schema contracts
    Given the "<service>" microservice base URL is configured
    When the API client requests "<method>" "<path>" on "<service>"
    Then the response Content-Type should be "application/json" and match the OpenAPI schema

    Examples:
      | service   | method | path      |
      | inventory | GET    | /products |
      | cart      | POST   | /cart     |
      | checkout  | POST   | /orders   |

  @pending @api @e2e
  Scenario: AC4 - Authenticated CRUD flow persists cart and checkout totals consistently
    Given an authenticated API session for "standard_user"
    When the API client fetches inventory, updates cart items, and submits an order
    Then create, read, update, and delete operations should return 200, 201, or 204 consistently

  @pending @api @resilience
  Scenario: AC5 - Upstream checkout degrades gracefully when a downstream dependency fails
    Given a downstream payment or inventory service returns HTTP 503
    When the API client submits a checkout order
    Then the upstream service should return HTTP 502, 503, or 504 with zero orphaned charges

  @pending @api @negative
  Scenario Outline: AC6 - Invalid API payloads return 400 or 404 and never 500
    Given the "<service>" microservice base URL is configured
    When the API client sends invalid input "<invalid_case>" to "<service>"
    Then the API should return HTTP <status> with a structured error code

    Examples:
      | service   | invalid_case       | status |
      | cart      | malformed JSON     | 400    |
      | cart      | negative quantity  | 400    |
      | inventory | nonexistent itemId | 404    |

  @pending @api @performance
  Scenario: AC7 & AC8 - Baseline API calls meet p95 latency SLAs and emit CI telemetry
    Given the "inventory" microservice base URL is configured
    When the API client executes baseline read requests with correlation IDs
    Then p95 latency should stay under 300 ms with zero unexpected 5xx responses
