package automation.stepdefinitions;

import automation.support.FeatureAvailability;
import io.cucumber.java.en.Given;
import io.cucumber.java.en.Then;
import io.cucumber.java.en.When;
import net.serenitybdd.core.Serenity;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

public class ApiMicroserviceSteps {

    private static final HttpClient HTTP_CLIENT = HttpClient.newBuilder()
            .connectTimeout(Duration.ofSeconds(10))
            .build();

    private int lastStatusCode;
    private long lastDurationMs;

    @When("the API client sends a GET request to the base storefront URL")
    public void sendGetToBaseStorefrontUrl() throws IOException, InterruptedException {
        String baseUrl = System.getProperty("webdriver.base.url", "https://www.saucedemo.com");
        HttpRequest request = HttpRequest.newBuilder(URI.create(baseUrl))
                .timeout(Duration.ofSeconds(10))
                .GET()
                .build();
        long start = System.nanoTime();
        HttpResponse<Void> response = HTTP_CLIENT.send(
                request, HttpResponse.BodyHandlers.discarding());
        lastDurationMs = (System.nanoTime() - start) / 1_000_000L;
        lastStatusCode = response.statusCode();
        Serenity.recordReportData()
                .withTitle("HTTP Probe: GET " + baseUrl)
                .andContents("Status: " + lastStatusCode + "\nLatency: " + lastDurationMs + " ms");
    }

    @Then("the API should respond with HTTP {int} within {long} ms")
    public void verifyStatusAndLatency(int expectedStatus, long maxLatencyMs) {
        assertEquals(expectedStatus, lastStatusCode);
        assertTrue(lastDurationMs <= maxLatencyMs,
                "Expected latency <= " + maxLatencyMs + " ms but took " + lastDurationMs + " ms");
    }

    @Given("the {string} microservice base URL is configured")
    public void verifyMicroserviceConfigured(String service) {
        String propKey = "api." + service + ".base.url";
        String configured = System.getProperty(propKey);
        if (configured == null || configured.isBlank()) {
            FeatureAvailability.requireNotYetBuilt(
                    service + " microservice API",
                    "Public SauceDemo is a static SPA with no backend REST APIs; "
                            + "pass -D" + propKey + "=https://... once deployed"
            );
        }
    }

    @Given("an authenticated API session for {string}")
    public void authenticatedApiSession(String username) {
        FeatureAvailability.requireNotYetBuilt(
                "Auth REST API",
                "Configure -Dapi.auth.base.url to obtain JWT token for " + username
        );
    }

    @Given("a downstream payment or inventory service returns HTTP {int}")
    public void simulateDownstreamFault(int statusCode) {
        FeatureAvailability.requireNotYetBuilt(
                "Microservice Fault Injection",
                "Requires WireMock/Toxiproxy or staging chaos endpoint returning HTTP " + statusCode
        );
    }

    @When("the API client requests GET {string} on {string}")
    public void requestHealthEndpoint(String path, String service) {
        FeatureAvailability.requireNotYetBuilt(
                service + " " + path, "Awaiting microservice deployment");
    }

    @When("the API client calls POST {string} with {string}")
    public void callAuthLogin(String path, String accountCase) {
        FeatureAvailability.requireNotYetBuilt("Auth " + path, "Case: " + accountCase);
    }

    @When("the API client requests {string} {string} on {string}")
    public void callContractEndpoint(String method, String path, String service) {
        FeatureAvailability.requireNotYetBuilt(service + " " + method + " " + path, "OpenAPI contract");
    }

    @When("the API client fetches inventory, updates cart items, and submits an order")
    public void executeCrudJourney() {
        FeatureAvailability.requireNotYetBuilt("API CRUD Journey", "Awaiting backend microservices");
    }

    @When("the API client submits a checkout order")
    public void submitCheckoutOrder() {
        FeatureAvailability.requireNotYetBuilt("Checkout API", "Awaiting checkout microservice");
    }

    @When("the API client sends invalid input {string} to {string}")
    public void sendInvalidInput(String invalidCase, String service) {
        FeatureAvailability.requireNotYetBuilt(service + " validation", "Case: " + invalidCase);
    }

    @When("the API client executes baseline read requests with correlation IDs")
    public void executeBaselineReadRequests() {
        FeatureAvailability.requireNotYetBuilt("API Latency SLA", "Awaiting inventory microservice");
    }

    @Then("the service should return HTTP {int} with a healthy dependency payload")
    public void assertHealthyPayload(int expectedStatus) {
        FeatureAvailability.requireNotYetBuilt("Health assertion", "Expected HTTP " + expectedStatus);
    }

    @Then("the API should respond with HTTP {int} and standardized auth payload")
    public void assertAuthPayload(int expectedStatus) {
        FeatureAvailability.requireNotYetBuilt("Auth assertion", "Expected HTTP " + expectedStatus);
    }

    @Then("the response Content-Type should be {string} and match the OpenAPI schema")
    public void assertOpenApiContract(String contentType) {
        FeatureAvailability.requireNotYetBuilt("Schema assertion", "Expected " + contentType);
    }

    @Then("create, read, update, and delete operations should return 200, 201, or 204 consistently")
    public void assertCrudConsistency() {
        FeatureAvailability.requireNotYetBuilt("CRUD consistency", "Awaiting backend microservices");
    }

    @Then("the upstream service should return HTTP 502, 503, or 504 with zero orphaned charges")
    public void assertGracefulDegradation() {
        FeatureAvailability.requireNotYetBuilt("Resilience assertion", "Awaiting fault-injection env");
    }

    @Then("the API should return HTTP {int} with a structured error code")
    public void assertValidationError(int expectedStatus) {
        FeatureAvailability.requireNotYetBuilt("Validation assertion", "Expected " + expectedStatus);
    }

    @Then("p95 latency should stay under {int} ms with zero unexpected 5xx responses")
    public void assertP95Latency(int maxP95Ms) {
        FeatureAvailability.requireNotYetBuilt("SLA assertion", "Target p95 < " + maxP95Ms + " ms");
    }
}
