package automation.analyst;

import java.util.List;
import java.util.Locale;

public final class TestDataGenerator {

    private TestDataGenerator() {
    }

    public record EdgeCaseDataset(
            String profile,
            String summary,
            List<String> categories,
            String gherkinOutlineSnippet) {
    }

    public static EdgeCaseDataset generate(String story, String rawProfile) {
        String profile = detectProfile(story, rawProfile);
        return switch (profile) {
            case "authentication" -> new EdgeCaseDataset(
                    "authentication",
                    "Generated 6 security & boundary login edge cases (blank, spaces, SQLi, Unicode, max).",
                    List.of("Blank input", "Leading/trailing spaces", "SQL injection", "Over-length 65 chars",
                            "Unicode characters", "Case sensitivity"),
                    """
                      @negative @boundary @synthetic-data
                      Scenario Outline: Synthetic boundary and security login inputs are rejected safely
                        Given Colin is on the SauceDemo login page
                        When he attempts to log in with username "<username>" and password "<password>"
                        Then he should see the login error "<expected_error>"

                        Examples:
                          | case         | username          | password     | expected_error                     |
                          | Blank pwd    | standard_user     |              | Password is required               |
                          | Spaces       | " standard_user " | secret_sauce | Username and password do not match |
                          | SQL injection| admin' OR '1'='1' | secret_sauce | Username and password do not match |
                          | Uppercase    | standard_user     | SECRET_SAUCE | Username and password do not match |
                          | Unicode      | user_日本語       | P@ssw0rd_é!  | Username and password do not match |
                          | Over-length  | standard_user     | AAAA_65_MAX  | Username and password do not match |
                    """
            );
            case "checkout" -> new EdgeCaseDataset(
                    "checkout",
                    "Generated 5 checkout boundary datasets (Unicode names, hyphenated, XSS, boundary zip).",
                    List.of("International Unicode", "Hyphenated surname", "XSS script tag", "Boundary postal code"),
                    """
                      @boundary @synthetic-data @pending @stage:In_Dev_Backlog
                      Scenario Outline: Checkout form handles international and boundary customer data
                        Given Sarah is logged in as "a standard user"
                        When she adds "Sauce Labs Backpack" to the shopping cart
                        And she opens the shopping cart
                        And she proceeds to checkout
                        And she submits checkout details:
                          | firstName    | lastName    | postalCode    |
                          | <first_name> | <last_name> | <postal_code> |
                        Then she should see an accurate order summary total

                        Examples:
                          | case               | first_name       | last_name       | postal_code |
                          | Standard US        | Sarah            | Connor          | 90210       |
                          | International UTF8 | Renée-José       | Müller-Østergaard | SW1A 1AA  |
                          | Apostrophe name    | Liam             | O'Connor        | 10001-4321  |
                          | Single-char min    | A                | B               | 0           |
                          | XSS payload check  | <script>x</script> | SafeUser      | 99999       |
                    """
            );
            case "api" -> new EdgeCaseDataset(
                    "api",
                    "Generated 5 API fuzz & negative contract payloads (malformed JSON, negative qty, invalid ID).",
                    List.of("Malformed JSON", "Negative quantity", "Non-existent ID", "Missing required field"),
                    """
                      @api @negative @boundary @synthetic-data @pending @stage:In_Dev_Backlog
                      Scenario Outline: API endpoints reject synthetic fuzz and malformed payloads cleanly
                        Given the "<service>" microservice base URL is configured
                        When the API client sends invalid input "<payload_case>" to "<service>"
                        Then the API should return HTTP <status> with a structured error code

                        Examples:
                          | service   | payload_case                 | status |
                          | cart      | malformed-json-unclosed      | 400    |
                          | cart      | negative-quantity-minus-5    | 400    |
                          | inventory | unknown-product-id-9999999   | 404    |
                          | orders    | missing-required-postal-code | 400    |
                          | orders    | xss-injection-in-notes-field | 400    |
                    """
            );
            default -> new EdgeCaseDataset(
                    "generic",
                    "Generated 5 universal boundary & fuzz test cases (empty, whitespace, Unicode, XSS, max length).",
                    List.of("Empty string", "Whitespace only", "Unicode/Emoji", "XSS script injection", "Max length"),
                    """
                      @boundary @negative @synthetic-data @pending @stage:In_Dev_Backlog
                      Scenario Outline: Story input field validates synthetic boundary and fuzz values
                        Given Sarah is on the target sprint form
                        When she submits boundary input "<input_value>" for the story field
                        Then the form should block submission with a clear validation message

                        Examples:
                          | case             | input_value            |
                          | Empty value      |                        |
                          | Spaces only      | (spaces)               |
                          | Unicode & Emoji  | Café_日本語_🛒         |
                          | XSS Injection    | <script>alert(1)</script> |
                          | Over-length key  | XXXX_65_CHAR_BOUNDARY  |
                    """
            );
        };
    }

    private static String detectProfile(String story, String rawProfile) {
        if (rawProfile != null && !rawProfile.isBlank() && !"auto".equalsIgnoreCase(rawProfile.trim())) {
            return rawProfile.trim().toLowerCase(Locale.ROOT);
        }
        String lower = story == null ? "" : story.toLowerCase(Locale.ROOT);
        if (lower.contains("password") || lower.contains("login") || lower.contains("auth")) {
            return "authentication";
        }
        if (lower.contains("api") || lower.contains("microservice") || lower.contains("endpoint")) {
            return "api";
        }
        if (lower.contains("checkout") || lower.contains("cart") || lower.contains("postal")
                || lower.contains("order")) {
            return "checkout";
        }
        return "generic";
    }
}
