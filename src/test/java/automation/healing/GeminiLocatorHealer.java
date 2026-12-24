package automation.healing;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParseException;
import org.openqa.selenium.By;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.stream.Collectors;

public final class GeminiLocatorHealer {

    private static final Logger LOGGER = LoggerFactory.getLogger(GeminiLocatorHealer.class);
    private static final Gson GSON = new GsonBuilder().disableHtmlEscaping().create();
    private static final String ENDPOINT_TEMPLATE =
            "https://generativelanguage.googleapis.com/v1beta/models/%s:generateContent";
    private static final String FALLBACK_LITE_MODEL = "gemini-flash-lite-latest";
    private static final Duration REQUEST_TIMEOUT = Duration.ofSeconds(15);

    private static final HttpClient HTTP_CLIENT = HttpClient.newBuilder()
            .connectTimeout(Duration.ofSeconds(10))
            .build();

    private static final AtomicInteger CALL_COUNTER = new AtomicInteger(0);

    private GeminiLocatorHealer() {
    }

    public static Optional<HealingResult> heal(
            String targetName,
            String failedLocator,
            List<DomCandidate> candidates) {
        if (!HealingConfig.isGeminiEnabled() || candidates == null || candidates.isEmpty()) {
            return Optional.empty();
        }

        int maxCalls = HealingConfig.maxAiCallsPerRun();
        int currentCall = CALL_COUNTER.incrementAndGet();
        if (currentCall > maxCalls) {
            LOGGER.warn(
                    "[SELF-HEALING] Gemini AI call limit ({}) reached for this test run; skipping AI heal for '{}'",
                    maxCalls,
                    targetName
            );
            return Optional.empty();
        }

        String apiKey = HealingConfig.geminiApiKey().orElse("");
        String primaryModel = HealingConfig.geminiModel();
        String requestBody = buildRequestPayload(targetName, failedLocator, candidates);

        Optional<HealingResult> primaryResult = callModel(primaryModel, apiKey, requestBody, targetName)
                .filter(r -> isCandidateSelector(r, candidates));
        if (primaryResult.isPresent()) {
            return primaryResult;
        }
        if (!FALLBACK_LITE_MODEL.equalsIgnoreCase(primaryModel)) {
            LOGGER.warn(
                    "[SELF-HEALING] Retrying Gemini healing for '{}' with fallback model '{}'",
                    targetName,
                    FALLBACK_LITE_MODEL
            );
            return callModel(FALLBACK_LITE_MODEL, apiKey, requestBody, targetName)
                    .filter(r -> isCandidateSelector(r, candidates));
        }
        return Optional.empty();
    }

    private static boolean isCandidateSelector(HealingResult result, List<DomCandidate> candidates) {
        if (result == null || result.locator() == null) {
            return false;
        }
        String locatorStr = result.locator().toString();
        String selector = locatorStr.startsWith("By.cssSelector: ")
                ? locatorStr.substring("By.cssSelector: ".length()).trim()
                : locatorStr.trim();
        return candidates.stream().anyMatch(c -> selector.equals(c.cssSelector()));
    }

    private static Optional<HealingResult> callModel(
            String model,
            String apiKey,
            String requestBody,
            String targetName) {
        String endpoint = String.format(ENDPOINT_TEMPLATE, model);
        HttpRequest request = HttpRequest.newBuilder()
                .uri(URI.create(endpoint))
                .timeout(REQUEST_TIMEOUT)
                .header("Content-Type", "application/json")
                .header("x-goog-api-key", apiKey)
                .POST(HttpRequest.BodyPublishers.ofString(requestBody))
                .build();

        try {
            HttpResponse<String> response = HTTP_CLIENT.send(request, HttpResponse.BodyHandlers.ofString());
            if (response.statusCode() == 429) {
                LOGGER.warn(
                        "[SELF-HEALING] Gemini Free Tier rate limit (HTTP 429) for model '{}' while healing '{}'.",
                        model,
                        targetName
                );
                return Optional.empty();
            }
            if (response.statusCode() < 200 || response.statusCode() >= 300) {
                LOGGER.warn(
                        "[SELF-HEALING] Gemini API returned HTTP {} for model '{}' while healing '{}': {}",
                        response.statusCode(),
                        model,
                        targetName,
                        extractErrorMessage(response.body())
                );
                return Optional.empty();
            }
            return parseApiResponse(response.body());
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            LOGGER.warn("[SELF-HEALING] Gemini API request interrupted while healing '{}'", targetName);
            return Optional.empty();
        } catch (IOException e) {
            LOGGER.warn(
                    "[SELF-HEALING] Unable to reach Gemini API while healing '{}': {}",
                    targetName,
                    e.getMessage()
            );
            return Optional.empty();
        }
    }

    static String buildRequestPayload(
            String targetName,
            String failedLocator,
            List<DomCandidate> candidates) {
        String candidateList = candidates.stream()
                .map(DomCandidate::summaryLine)
                .collect(Collectors.joining("\n"));

        String prompt = """
                You are a Selenium test locator self-healing assistant.
                A UI locator failed to match any element on the current web page.
                Choose the single best matching CSS selector ONLY from the candidate elements listed below.
                If none of the candidates reasonably match the intended element, return an empty cssSelector.

                Intended element description: %s
                Broken locator: %s

                Visible interactive candidates on page:
                %s

                Respond with JSON matching:
                {
                  "cssSelector": "<exact css value from a candidate or empty string>",
                  "confidence": 0.0,
                  "reason": "<short explanation>"
                }
                """.formatted(targetName, failedLocator, candidateList);

        JsonObject textPart = new JsonObject();
        textPart.addProperty("text", prompt);

        JsonArray parts = new JsonArray();
        parts.add(textPart);

        JsonObject content = new JsonObject();
        content.add("parts", parts);

        JsonArray contents = new JsonArray();
        contents.add(content);

        JsonObject generationConfig = new JsonObject();
        generationConfig.addProperty("temperature", 0.0);
        generationConfig.addProperty("responseMimeType", "application/json");

        JsonObject root = new JsonObject();
        root.add("contents", contents);
        root.add("generationConfig", generationConfig);

        return GSON.toJson(root);
    }

    static Optional<HealingResult> parseApiResponse(String responseBody) {
        if (responseBody == null || responseBody.isBlank()) {
            return Optional.empty();
        }
        try {
            JsonObject root = GSON.fromJson(responseBody, JsonObject.class);
            JsonArray candidates = root.getAsJsonArray("candidates");
            if (candidates == null || candidates.isEmpty()) {
                return Optional.empty();
            }
            JsonObject first = candidates.get(0).getAsJsonObject();
            JsonObject content = first.getAsJsonObject("content");
            if (content == null) {
                return Optional.empty();
            }
            JsonArray parts = content.getAsJsonArray("parts");
            if (parts == null || parts.isEmpty()) {
                return Optional.empty();
            }

            String rawText = "";
            for (JsonElement element : parts) {
                if (!element.isJsonObject()) {
                    continue;
                }
                JsonObject part = element.getAsJsonObject();
                boolean isThought = part.has("thought")
                        && part.get("thought").isJsonPrimitive()
                        && part.get("thought").getAsBoolean();
                String text = stringField(part, "text");
                if (!text.isBlank() && !isThought) {
                    rawText = text;
                    break;
                }
            }
            if (rawText.isBlank()) {
                return Optional.empty();
            }
            String cleanedJson = stripMarkdownFences(rawText);
            JsonObject suggestion = GSON.fromJson(cleanedJson, JsonObject.class);
            if (suggestion == null) {
                return Optional.empty();
            }

            String cssSelector = stringField(suggestion, "cssSelector");
            if (cssSelector.isBlank()) {
                return Optional.empty();
            }

            double confidence = doubleField(suggestion, "confidence", 0.80);
            String reason = stringField(suggestion, "reason");
            if (reason.isBlank()) {
                reason = "Proposed by Gemini (" + HealingConfig.geminiModel() + ")";
            }

            return Optional.of(new HealingResult(
                    By.cssSelector(cssSelector),
                    HealingStrategy.GEMINI_AI,
                    Math.max(0.0, Math.min(1.0, confidence)),
                    reason
            ));
        } catch (JsonParseException | IllegalStateException | NullPointerException e) {
            LOGGER.warn("[SELF-HEALING] Could not parse Gemini response JSON: {}", e.getMessage());
            return Optional.empty();
        }
    }

    static void resetCallCounterForTests() {
        CALL_COUNTER.set(0);
    }

    private static String stripMarkdownFences(String text) {
        if (text.startsWith("```")) {
            int firstNewline = text.indexOf('\n');
            int lastFence = text.lastIndexOf("```");
            if (firstNewline > 0 && lastFence > firstNewline) {
                return text.substring(firstNewline + 1, lastFence).trim();
            }
        }
        return text;
    }

    private static String stringField(JsonObject obj, String field) {
        JsonElement element = obj.get(field);
        return element == null || element.isJsonNull() ? "" : element.getAsString().trim();
    }

    private static double doubleField(JsonObject obj, String field, double defaultValue) {
        JsonElement element = obj.get(field);
        if (element == null || element.isJsonNull()) {
            return defaultValue;
        }
        try {
            return element.getAsDouble();
        } catch (NumberFormatException | UnsupportedOperationException e) {
            return defaultValue;
        }
    }

    private static String extractErrorMessage(String responseBody) {
        if (responseBody == null || responseBody.isBlank()) {
            return "(empty response)";
        }
        try {
            JsonObject root = GSON.fromJson(responseBody, JsonObject.class);
            if (root != null && root.has("error") && root.get("error").isJsonObject()) {
                String msg = stringField(root.getAsJsonObject("error"), "message");
                if (!msg.isBlank()) {
                    return msg;
                }
            }
        } catch (JsonParseException | IllegalStateException ignored) {
            // Fall through to truncated raw body
        }
        return responseBody.length() > 200 ? responseBody.substring(0, 200) + "..." : responseBody;
    }
}
