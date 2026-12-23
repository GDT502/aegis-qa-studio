package automation.support;

import automation.model.Customer;
import com.google.gson.Gson;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParseException;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

public final class SyntheticTestDataLoader {

    private static final Gson GSON = new Gson();
    private static final Path FIXTURE_DIR = Path.of("src/test/resources/testdata");

    private SyntheticTestDataLoader() {
    }

    public record CheckoutFixtureRecord(
            String datasetId,
            String orderId,
            Customer customer,
            String itemName,
            boolean fromSavedFixture) {
    }

    public record AuthFuzzRecord(
            String datasetId,
            String caseName,
            String username,
            String password,
            boolean fromSavedFixture) {
    }

    public static CheckoutFixtureRecord loadLatestCheckoutRecord() {
        return loadCheckoutRecordFrom(FIXTURE_DIR.resolve("ecommerce_fixture.json"));
    }

    public static CheckoutFixtureRecord loadCheckoutRecordFrom(Path fixturePath) {
        JsonObject root = readJson(fixturePath);
        if (root != null && root.has("records") && root.get("records").isJsonArray()) {
            String datasetId = str(root, "datasetId", "DS-LOCAL");
            JsonArray records = root.getAsJsonArray("records");
            for (JsonElement el : records) {
                if (!el.isJsonObject()) {
                    continue;
                }
                JsonObject rec = el.getAsJsonObject();
                String item = str(rec, "item", "");
                String first = str(rec, "firstName", "");
                String last = str(rec, "lastName", "");
                String zip = str(rec, "postalCode", "");
                if (!item.isBlank() && !first.isBlank() && !last.isBlank() && !zip.isBlank()) {
                    return new CheckoutFixtureRecord(
                            datasetId,
                            str(rec, "orderId", "ORD-SYNTH"),
                            new Customer(first, last, zip),
                            item,
                            true
                    );
                }
            }
        }
        return new CheckoutFixtureRecord(
                "DS-DEFAULT",
                "ORD-DEFAULT",
                new Customer("Sarah", "Connor", "90210"),
                "Sauce Labs Backpack",
                false
        );
    }

    public static List<AuthFuzzRecord> loadLatestAuthFuzzRecords() {
        return loadAuthFuzzRecordsFrom(FIXTURE_DIR.resolve("authentication_fixture.json"));
    }

    public static List<AuthFuzzRecord> loadAuthFuzzRecordsFrom(Path fixturePath) {
        JsonObject root = readJson(fixturePath);
        List<AuthFuzzRecord> fuzz = new ArrayList<>();
        if (root != null && root.has("records") && root.get("records").isJsonArray()) {
            String datasetId = str(root, "datasetId", "DS-LOCAL");
            for (JsonElement el : root.getAsJsonArray("records")) {
                if (!el.isJsonObject()) {
                    continue;
                }
                JsonObject rec = el.getAsJsonObject();
                String expected = str(rec, "expectedOutcome", "").toLowerCase();
                if (expected.contains("reject") || expected.contains("locked")) {
                    String username = str(rec, "username", "");
                    String password = str(rec, "password", "bad_pwd");
                    String label = str(rec, "case", str(rec, "persona", "Synthetic negative account"));
                    if (!username.isBlank()) {
                        fuzz.add(new AuthFuzzRecord(datasetId, label, username, password, true));
                    }
                }
            }
        }
        if (fuzz.isEmpty()) {
            fuzz.add(new AuthFuzzRecord(
                    "DS-DEFAULT",
                    "SQLi Fuzz User",
                    "admin' OR '1'='1'",
                    "bad_pwd",
                    false
            ));
        }
        return fuzz;
    }

    private static JsonObject readJson(Path file) {
        if (file == null || !Files.isRegularFile(file)) {
            return null;
        }
        try {
            return GSON.fromJson(Files.readString(file, StandardCharsets.UTF_8), JsonObject.class);
        } catch (IOException | JsonParseException ignored) {
            return null;
        }
    }

    private static String str(JsonObject obj, String key, String fallback) {
        if (obj == null || !obj.has(key) || obj.get(key).isJsonNull()) {
            return fallback;
        }
        return obj.get(key).getAsString();
    }
}
