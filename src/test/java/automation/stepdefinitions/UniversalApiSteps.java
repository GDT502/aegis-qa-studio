package automation.stepdefinitions;

import io.cucumber.java.en.Then;
import io.cucumber.java.en.When;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.Locale;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

public class UniversalApiSteps {

    private static final HttpClient HTTP_CLIENT = HttpClient.newBuilder()
            .connectTimeout(Duration.ofSeconds(10))
            .followRedirects(HttpClient.Redirect.NORMAL)
            .build();

    private HttpResponse<String> lastResponse;
    private long lastDurationMs;

    @When("the API client sends a GET request to the base storefront URL")
    public void sendGetRequestToBaseUrl() throws IOException, InterruptedException {
        sendRequest("GET", resolveBaseUrl());
    }

    @When("the API client sends a {word} request to {string}")
    public void sendMethodRequest(String method, String url) throws IOException, InterruptedException {
        sendRequest(method.toUpperCase(Locale.ROOT), url);
    }

    @Then("the API should respond with HTTP {int} within {int} ms")
    public void verifyStatusAndLatency(int expectedStatus, int maxMs) {
        assertNotNull(lastResponse, "No API response captured before assertion");
        assertEquals(expectedStatus, lastResponse.statusCode(),
                "Unexpected HTTP status code for " + lastResponse.uri());
        assertTrue(lastDurationMs <= maxMs,
                "Expected response within " + maxMs + " ms but took " + lastDurationMs + " ms");
    }

    @Then("the API should respond with HTTP {int}")
    public void verifyStatus(int expectedStatus) {
        assertNotNull(lastResponse, "No API response captured before assertion");
        assertEquals(expectedStatus, lastResponse.statusCode(),
                "Unexpected HTTP status code for " + lastResponse.uri());
    }

    @Then("the response should contain {string}")
    public void verifyResponseContains(String expectedFragment) {
        assertNotNull(lastResponse, "No API response captured before assertion");
        String body = lastResponse.body() == null ? "" : lastResponse.body();
        assertTrue(body.toLowerCase(Locale.ROOT).contains(expectedFragment.toLowerCase(Locale.ROOT)),
                "Expected response body to contain '" + expectedFragment + "'");
    }

    private void sendRequest(String method, String rawUrl) throws IOException, InterruptedException {
        URI uri = URI.create(resolveUrl(rawUrl));
        HttpRequest.Builder builder = HttpRequest.newBuilder(uri)
                .timeout(Duration.ofSeconds(15))
                .header("Accept", "application/json, text/html, */*");
        if ("POST".equals(method) || "PUT".equals(method) || "PATCH".equals(method)) {
            builder.method(method, HttpRequest.BodyPublishers.ofString("{}"));
        } else {
            builder.method(method, HttpRequest.BodyPublishers.noBody());
        }
        long startNanos = System.nanoTime();
        lastResponse = HTTP_CLIENT.send(builder.build(), HttpResponse.BodyHandlers.ofString());
        lastDurationMs = (System.nanoTime() - startNanos) / 1_000_000L;
    }

    private static String resolveBaseUrl() {
        String base = System.getProperty("aegis.base.url");
        if (base == null || base.isBlank()) {
            base = System.getProperty("webdriver.base.url");
        }
        if (base == null || base.isBlank()) {
            base = "https://www.saucedemo.com";
        }
        return base.trim().replaceAll("/+$", "");
    }

    private static String resolveUrl(String rawUrl) {
        String trimmed = rawUrl == null ? "" : rawUrl.trim();
        if (trimmed.startsWith("http://") || trimmed.startsWith("https://")) {
            return trimmed;
        }
        String base = resolveBaseUrl();
        return trimmed.startsWith("/") ? base + trimmed : base + "/" + trimmed;
    }
}
