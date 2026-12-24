package automation.analyst;

import automation.analyst.AnalystModels.FeatureSummary;
import com.google.gson.Gson;
import com.google.gson.GsonBuilder;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Random;
import java.util.regex.Pattern;
import java.util.stream.Stream;

public final class TestDataGraphService {

    private static final Gson GSON = new GsonBuilder().disableHtmlEscaping().setPrettyPrinting().create();
    private static final Pattern SAFE_NAME = Pattern.compile("^[a-z0-9][a-z0-9_-]{1,50}$");

    private static final String[] FIRST_NAMES = {
            "Sarah", "Marcus", "Elena", "Priya", "Devon", "Nadia", "Liam", "Aisha"
    };
    private static final String[] LAST_NAMES = {
            "Connor", "Vance", "O'Connor", "Patel", "Kowalski", "Chen", "Müller", "Silva"
    };
    private static final String[] POSTCODES = {
            "90210", "SW1A 1AA", "10001", "M5V 2T6", "EC2A 4NE", "94107", "2000", "75001"
    };
    private static final String[][] PRODUCTS = {
            {"Sauce Labs Backpack", "29.99", "SKU-BP-01"},
            {"Sauce Labs Bike Light", "9.99", "SKU-BL-02"},
            {"Sauce Labs Bolt T-Shirt", "15.99", "SKU-BT-03"},
            {"Sauce Labs Fleece Jacket", "49.99", "SKU-FJ-04"},
            {"Sauce Labs Onesie", "7.99", "SKU-ON-05"}
    };

    private final Path projectRoot;
    private final WorkspaceScanner scanner;
    private volatile DataGraphResponse latestGraph;
    private volatile boolean cleared;

    public TestDataGraphService(Path projectRoot) {
        this.projectRoot = projectRoot.toAbsolutePath().normalize();
        this.scanner = new WorkspaceScanner(this.projectRoot);
        this.cleared = Files.isRegularFile(this.projectRoot.resolve(".analyst-data/.testdata-cleared"));
    }

    public record DataNode(
            String id,
            String label,
            String neoLabel,
            String tier,
            String color,
            String subtitle,
            Map<String, Object> properties) {
    }

    public record DataRelationship(
            String id,
            String from,
            String to,
            String type) {
    }

    public record DataGraphResponse(
            String datasetId,
            String domain,
            long seed,
            String generatedAt,
            boolean fuzzIncluded,
            int nodeCount,
            int relationshipCount,
            List<DataNode> nodes,
            List<DataRelationship> relationships,
            String gherkinExamples,
            String jsonFixture,
            List<String> savedFixtures) {
    }

    public boolean isCleared() {
        return cleared || Files.isRegularFile(projectRoot.resolve(".analyst-data/.testdata-cleared"));
    }

    public DataGraphResponse emptyGraph() {
        return new DataGraphResponse(
                "EMPTY",
                "none",
                0L,
                "",
                false,
                0,
                0,
                List.of(),
                List.of(),
                "",
                "",
                listSavedFixtures()
        );
    }

    public void clearGraph() {
        this.cleared = true;
        this.latestGraph = null;
        try {
            Path marker = projectRoot.resolve(".analyst-data/.testdata-cleared");
            Files.createDirectories(marker.getParent());
            Files.writeString(marker, Instant.now().toString(), StandardCharsets.UTF_8);
        } catch (IOException ignored) {
            // Best effort
        }
    }

    public void resetClearedFlag() {
        this.cleared = false;
        try {
            Files.deleteIfExists(projectRoot.resolve(".analyst-data/.testdata-cleared"));
        } catch (IOException ignored) {
            // Best effort
        }
    }

    public DataGraphResponse currentGraph() {
        List<FeatureSummary> features = scanner.scanFeatures();
        if (isCleared()) {
            if (features.isEmpty()) {
                return emptyGraph();
            }
            return synthesizeForWorkspaceTests("Workspace Auto-Sync", "", "");
        }
        if (latestGraph == null) {
            if (!features.isEmpty()) {
                return synthesizeForWorkspaceTests("Workspace Auto-Sync", "", "");
            }
            return generate("ecommerce", 3, true, "");
        }
        return withSavedFixtures(latestGraph);
    }

    public DataGraphResponse currentOrGenerate() {
        if (latestGraph == null) {
            List<FeatureSummary> features = scanner.scanFeatures();
            if (!features.isEmpty()) {
                return synthesizeForWorkspaceTests("Workspace Auto-Sync", "", "");
            }
            return generate("ecommerce", 3, true, "");
        }
        return withSavedFixtures(latestGraph);
    }

    /**
     * Synthesizes fresh synthetic test data tailored to the workspace's active features
     * (either pre-run when stories/features are saved or at runtime when a suite starts),
     * persists JSON fixtures under src/test/resources/testdata/, and updates the lineage graph.
     */
    public synchronized DataGraphResponse synthesizeForWorkspaceTests(
            String triggerSource,
            String targetUrl,
            String tagFilter) {
        List<FeatureSummary> allFeatures = scanner.scanFeatures();
        if (allFeatures.isEmpty()) {
            return emptyGraph();
        }
        List<FeatureSummary> scoped = filterFeaturesByTag(allFeatures, tagFilter);
        if (scoped.isEmpty()) {
            scoped = allFeatures;
        }

        boolean needsAuth = false;
        boolean needsApi = false;
        boolean needsEcommerce = false;
        for (FeatureSummary f : scoped) {
            String hay = (f.relativePath() + " " + f.capability() + " "
                    + f.featureTitle() + " " + String.join(" ", f.tags())).toLowerCase(Locale.ROOT);
            if (hay.contains("auth") || hay.contains("login") || hay.contains("password")
                    || hay.contains("portal") || hay.contains("security")) {
                needsAuth = true;
            }
            if (hay.contains("api") || hay.contains("microservice") || hay.contains("endpoint")
                    || hay.contains("pokemon") || hay.contains("jsonplaceholder")) {
                needsApi = true;
            }
            if (hay.contains("shop") || hay.contains("checkout") || hay.contains("cart")
                    || hay.contains("catalog") || hay.contains("book") || hay.contains("product")
                    || hay.contains("saucedemo") || hay.contains("order") || hay.contains("ui_controls")) {
                needsEcommerce = true;
            }
        }

        int activeDomains = (needsAuth ? 1 : 0) + (needsApi ? 1 : 0) + (needsEcommerce ? 1 : 0);
        String sourceNote = (triggerSource == null || triggerSource.isBlank())
                ? "Auto-synthesized for workspace tests"
                : triggerSource.trim();
        String prompt = sourceNote + " (" + scoped.size() + " feature(s))";

        String resolvedDomain;
        if (activeDomains > 1) {
            resolvedDomain = "multi-domain";
        } else if (needsAuth) {
            resolvedDomain = "authentication";
        } else if (needsApi) {
            resolvedDomain = "api";
        } else {
            resolvedDomain = "ecommerce";
        }

        DataGraphResponse generated = generateInternal(
                resolvedDomain, 3, true, prompt, targetUrl, scoped, needsAuth, needsApi, needsEcommerce);
        persistAutoFixtures(generated, needsAuth, needsApi, needsEcommerce);
        DataGraphResponse refreshed = withSavedFixtures(generated);
        this.latestGraph = refreshed;
        return refreshed;
    }

    public DataGraphResponse generate(String rawDomain, int rawCount, boolean includeFuzz, String customPrompt) {
        String domain = normalizeDomain(rawDomain);
        List<FeatureSummary> allFeatures = scanner.scanFeatures();
        boolean multi = "multi-domain".equals(domain);
        return generateInternal(
                domain, rawCount, includeFuzz, customPrompt, "", allFeatures,
                multi || "authentication".equals(domain),
                multi || "api".equals(domain),
                multi || "ecommerce".equals(domain)
        );
    }

    private DataGraphResponse generateInternal(
            String domain,
            int rawCount,
            boolean includeFuzz,
            String customPrompt,
            String targetUrl,
            List<FeatureSummary> candidateFeatures,
            boolean includeAuth,
            boolean includeApi,
            boolean includeEcommerce) {
        resetClearedFlag();
        int count = Math.max(1, Math.min(6, rawCount <= 0 ? 3 : rawCount));
        long seed = System.currentTimeMillis() % 100_000L;
        Random rng = new Random(seed);

        List<DataNode> nodes = new ArrayList<>();
        List<DataRelationship> rels = new ArrayList<>();
        List<Map<String, Object>> fixtureRecords = new ArrayList<>();
        StringBuilder gherkin = new StringBuilder();

        String resolvedUrl = (targetUrl == null || targetUrl.isBlank())
                ? "https://www.saucedemo.com"
                : targetUrl.trim();

        // === TIER 1: UPSTREAM SOURCES & RULES ===
        String promptNote = customPrompt == null || customPrompt.isBlank()
                ? "Auto-synthesized from Aegis QA workspace schema"
                : customPrompt.trim();
        nodes.add(new DataNode(
                "up-schema",
                domainTitle(domain) + " Schema",
                ":SchemaSource",
                "UPSTREAM",
                "#38bdf8",
                "Upstream Contract",
                orderedMap("domain", domain, "seed", seed, "prompt", promptNote)
        ));
        nodes.add(new DataNode(
                "up-env",
                "QA Env Seed",
                ":Environment",
                "UPSTREAM",
                "#06b6d4",
                "Target Environment",
                orderedMap("baseUrl", resolvedUrl, "locale", "en-US", "currency", "USD")
        ));
        if (includeFuzz) {
            nodes.add(new DataNode(
                    "up-fuzz",
                    "Edge & Fuzz Rules",
                    ":FuzzPolicy",
                    "UPSTREAM",
                    "#f59e0b",
                    "Boundary + Security",
                    orderedMap("rules", List.of("Unicode UTF-8", "SQLi/XSS", "Blank fields", "Price rounding"))
            ));
        }

        // === TIER 2: GENERATED SYNTHETIC TEST DATA ENTITIES ===
        int relSeq = 1;
        List<String> coreOrderOrPayloadIds = new ArrayList<>();
        List<String> fuzzNodeIds = new ArrayList<>();

        if ("multi-domain".equals(domain)) {
            gherkin.append("    Examples:\n");
            gherkin.append("      | domain         | synthetic_key       | payload_or_user        "
                    + "| expected_outcome |\n");

            if (includeAuth) {
                String synthUser = "qa_" + FIRST_NAMES[rng.nextInt(FIRST_NAMES.length)].toLowerCase(Locale.ROOT)
                        + "_" + (100 + rng.nextInt(899));
                Map<String, Object> authProps = orderedMap(
                        "domain", "authentication",
                        "persona", "Synthetic Auth User",
                        "username", synthUser,
                        "password", "P@ss_" + (1000 + rng.nextInt(8999)),
                        "expectedOutcome", "Authenticated or Rejected per scenario");
                nodes.add(new DataNode("data-acc-1", "Synth Auth User", ":Account", "DATA",
                        "#818cf8", synthUser, authProps));
                rels.add(new DataRelationship("r" + relSeq++, "up-schema", "data-acc-1", "SYNTHESIZES"));
                rels.add(new DataRelationship("r" + relSeq++, "up-env", "data-acc-1", "SEEDS"));
                coreOrderOrPayloadIds.add("data-acc-1");
                fixtureRecords.add(authProps);
                gherkin.append(String.format("      | %-14s | %-19s | %-22s | %-16s |%n",
                        "authentication", synthUser, "valid+negative matrix", "Verified"));
            }

            if (includeApi) {
                String cid = "CID-" + (1000 + rng.nextInt(8999));
                Map<String, Object> apiProps = orderedMap(
                        "domain", "api",
                        "method", "GET",
                        "endpoint", "/api/v2/pokemon/pikachu",
                        "expectedStatus", 200,
                        "correlationId", cid,
                        "profile", "synthetic-contract-probe");
                nodes.add(new DataNode("data-api-1", "Synthetic API Probe", ":ApiPayload", "DATA",
                        "#38bdf8", cid + " (200)", apiProps));
                rels.add(new DataRelationship("r" + relSeq++, "up-schema", "data-api-1", "GENERATES"));
                rels.add(new DataRelationship("r" + relSeq++, "up-env", "data-api-1", "TARGETS"));
                coreOrderOrPayloadIds.add("data-api-1");
                fixtureRecords.add(apiProps);
                gherkin.append(String.format("      | %-14s | %-19s | %-22s | %-16s |%n",
                        "api", cid, "GET /api/v2/pokemon", "HTTP 200"));
            }

            if (includeEcommerce) {
                String fn = FIRST_NAMES[rng.nextInt(FIRST_NAMES.length)];
                String ln = LAST_NAMES[rng.nextInt(LAST_NAMES.length)];
                String zip = POSTCODES[rng.nextInt(POSTCODES.length)];
                String[] pr = PRODUCTS[rng.nextInt(PRODUCTS.length)];
                double price = Double.parseDouble(pr[1]);
                double tax = Math.round(price * 0.08 * 100.0) / 100.0;
                double total = Math.round((price + tax) * 100.0) / 100.0;
                String orderCode = "ORD-" + (1000 + rng.nextInt(8999));

                Map<String, Object> custProps = orderedMap(
                        "domain", "ecommerce", "firstName", fn, "lastName", ln, "postalCode", zip,
                        "email", (fn + "." + ln).toLowerCase(Locale.ROOT).replaceAll("[^a-z.]", "") + "@test.qa");
                Map<String, Object> ordProps = orderedMap(
                        "domain", "ecommerce", "orderId", orderCode,
                        "firstName", fn, "lastName", ln, "postalCode", zip,
                        "customer", fn + " " + ln, "item", pr[0],
                        "subtotal", price, "tax", tax, "total", total);

                nodes.add(new DataNode("data-cust-1", fn + " " + ln, ":Customer", "DATA",
                        "#a855f7", "ZIP " + zip, custProps));
                nodes.add(new DataNode("data-ord-1", orderCode, ":Order", "DATA",
                        "#10b981", "$" + String.format("%.2f", total), ordProps));
                rels.add(new DataRelationship("r" + relSeq++, "up-schema", "data-cust-1", "SYNTHESIZES"));
                rels.add(new DataRelationship("r" + relSeq++, "data-cust-1", "data-ord-1", "PLACES_ORDER"));
                coreOrderOrPayloadIds.add("data-ord-1");
                fixtureRecords.add(ordProps);
                gherkin.append(String.format("      | %-14s | %-19s | %-22s | $%-15.2f |%n",
                        "ecommerce", orderCode, fn + " " + ln, total));
            }

            if (includeFuzz) {
                Map<String, Object> sqli = orderedMap(
                        "case", "SQLi/XSS Boundary", "username", "admin' OR '1'='1'",
                        "password", "bad_pwd", "firstName", "Renée-José", "postalCode", "SW1A 1AA",
                        "expectedOutcome", "Rejected safely");
                nodes.add(new DataNode("data-fuzz-multi", "Adversarial Fuzz Set", ":FuzzBoundary", "DATA",
                        "#f43f5e", "SQLi + UTF-8 + Blank", sqli));
                rels.add(new DataRelationship("r" + relSeq++, "up-fuzz", "data-fuzz-multi", "MUTATES"));
                fuzzNodeIds.add("data-fuzz-multi");
                fixtureRecords.add(sqli);
                gherkin.append("      | security-fuzz  | FUZZ-SQLI-UTF8      | admin' OR '1'='1'      "
                        + "| Rejected safely  |\n");
            }
        } else if ("authentication".equals(domain)) {
            gherkin.append("    Examples:\n");
            gherkin.append("      | persona         | username             | password       | expected_outcome |\n");
            String[][] accounts = {
                    {"Standard Shopper", "standard_user", "secret_sauce", "Catalog visible"},
                    {"Locked Account", "locked_out_user", "secret_sauce", "Locked out error"},
                    {"Visual QA User", "visual_user", "secret_sauce", "Catalog visible"}
            };
            for (int i = 0; i < Math.min(count, accounts.length); i++) {
                String accId = "data-acc-" + (i + 1);
                String[] acc = accounts[i];
                Map<String, Object> props = orderedMap(
                        "persona", acc[0], "username", acc[1], "password", acc[2],
                        "expectedOutcome", acc[3], "role", i == 1 ? "LOCKED" : "ACTIVE");
                nodes.add(new DataNode(accId, acc[0], ":Account", "DATA", "#818cf8", acc[1], props));
                rels.add(new DataRelationship("r" + relSeq++, "up-schema", accId, "SYNTHESIZES"));
                rels.add(new DataRelationship("r" + relSeq++, "up-env", accId, "SEEDS"));
                coreOrderOrPayloadIds.add(accId);
                fixtureRecords.add(props);
                gherkin.append(String.format("      | %-15s | %-20s | %-14s | %-16s |%n",
                        acc[0], acc[1], acc[2], acc[3]));
            }
            if (includeFuzz) {
                Map<String, Object> sqli = orderedMap(
                        "case", "SQLi Payload", "username", "admin' OR '1'='1'",
                        "password", "bad_pwd", "expectedOutcome", "Rejected 401/Error");
                nodes.add(new DataNode("data-fuzz-sqli", "SQLi Fuzz User", ":FuzzAccount", "DATA",
                        "#f43f5e", "Adversarial Probe", sqli));
                rels.add(new DataRelationship("r" + relSeq++, "up-fuzz", "data-fuzz-sqli", "MUTATES"));
                fuzzNodeIds.add("data-fuzz-sqli");
                fixtureRecords.add(sqli);
                gherkin.append(
                        "      | SQLi Fuzz User  | admin' OR '1'='1'    | bad_pwd        | Rejected error   |\n");

                Map<String, Object> unicode = orderedMap(
                        "case", "Unicode Password", "username", "user_日本語",
                        "password", "P@ssw0rd_éü!", "expectedOutcome", "Rejected error");
                nodes.add(new DataNode("data-fuzz-utf8", "Unicode Auth", ":FuzzAccount", "DATA",
                        "#f43f5e", "UTF-8 Boundary", unicode));
                rels.add(new DataRelationship("r" + relSeq++, "up-fuzz", "data-fuzz-utf8", "MUTATES"));
                fuzzNodeIds.add("data-fuzz-utf8");
                fixtureRecords.add(unicode);
                gherkin.append(
                        "      | Unicode Auth    | user_日本語          | P@ssw0rd_éü!   | Rejected error   |\n");
            }
        } else if ("api".equals(domain)) {
            gherkin.append("    Examples:\n");
            gherkin.append("      | service   | method | endpoint       | expected_status | payload_profile |\n");
            String[][] payloads = {
                    {"catalog", "GET", "/api/products", "200", "valid-list"},
                    {"cart", "POST", "/api/cart", "201", "qty-2-backpack"},
                    {"orders", "POST", "/api/orders", "201", "valid-checkout"},
                    {"auth", "POST", "/api/login", "200", "jwt-standard"}
            };
            for (int i = 0; i < Math.min(count, payloads.length); i++) {
                String pId = "data-api-" + (i + 1);
                String[] pl = payloads[i];
                Map<String, Object> props = orderedMap(
                        "service", pl[0], "method", pl[1], "endpoint", pl[2],
                        "expectedStatus", Integer.parseInt(pl[3]), "correlationId", "CID-" + (1000 + rng.nextInt(8999)),
                        "profile", pl[4]);
                nodes.add(new DataNode(pId, pl[1] + " " + pl[2], ":ApiPayload", "DATA",
                        "#818cf8", pl[0] + " (" + pl[3] + ")", props));
                rels.add(new DataRelationship("r" + relSeq++, "up-schema", pId, "GENERATES"));
                rels.add(new DataRelationship("r" + relSeq++, "up-env", pId, "TARGETS"));
                coreOrderOrPayloadIds.add(pId);
                fixtureRecords.add(props);
                gherkin.append(String.format("      | %-9s | %-6s | %-14s | %-15s | %-15s |%n",
                        pl[0], pl[1], pl[2], pl[3], pl[4]));
            }
            if (includeFuzz) {
                Map<String, Object> badJson = orderedMap(
                        "service", "cart", "method", "POST", "endpoint", "/api/cart",
                        "expectedStatus", 400, "payload", "{ \"qty\": -5 }");
                nodes.add(new DataNode("data-fuzz-api", "Negative Qty 400", ":FuzzPayload", "DATA",
                        "#f43f5e", "Malformed Contract", badJson));
                rels.add(new DataRelationship("r" + relSeq++, "up-fuzz", "data-fuzz-api", "FUZZES"));
                fuzzNodeIds.add("data-fuzz-api");
                fixtureRecords.add(badJson);
                gherkin.append("      | cart      | POST   | /api/cart      | 400             | negative-qty    |\n");
            }
        } else {
            // Default E-Commerce: Customers -> Products -> Orders
            gherkin.append("    Examples:\n");
            gherkin.append("      | firstName    | lastName   | postalCode | item                     | total  |\n");
            int prodCount = Math.min(3, PRODUCTS.length);
            for (int p = 0; p < prodCount; p++) {
                String prodId = "data-prod-" + (p + 1);
                String[] pr = PRODUCTS[p];
                Map<String, Object> props = orderedMap("name", pr[0], "priceUsd", Double.parseDouble(pr[1]),
                        "sku", pr[2], "inStock", true);
                nodes.add(new DataNode(prodId, pr[0].replace("Sauce Labs ", ""), ":Product", "DATA",
                        "#a855f7", "$" + pr[1], props));
                rels.add(new DataRelationship("r" + relSeq++, "up-env", prodId, "CATALOG_ITEM"));
            }

            for (int i = 0; i < count; i++) {
                String fn = FIRST_NAMES[rng.nextInt(FIRST_NAMES.length)];
                String ln = LAST_NAMES[rng.nextInt(LAST_NAMES.length)];
                String zip = POSTCODES[rng.nextInt(POSTCODES.length)];
                int prodIdx = i % prodCount;
                String[] pr = PRODUCTS[prodIdx];
                double price = Double.parseDouble(pr[1]);
                double tax = Math.round(price * 0.08 * 100.0) / 100.0;
                double total = Math.round((price + tax) * 100.0) / 100.0;
                String orderCode = "ORD-" + (1000 + rng.nextInt(8999));

                String custId = "data-cust-" + (i + 1);
                String ordId = "data-ord-" + (i + 1);
                Map<String, Object> custProps = orderedMap(
                        "firstName", fn, "lastName", ln, "postalCode", zip,
                        "email", (fn + "." + ln).toLowerCase(Locale.ROOT).replaceAll("[^a-z.]", "") + "@test.qa");
                Map<String, Object> ordProps = orderedMap(
                        "orderId", orderCode, "firstName", fn, "lastName", ln, "postalCode", zip,
                        "customer", fn + " " + ln, "item", pr[0],
                        "subtotal", price, "tax", tax, "total", total);

                nodes.add(new DataNode(custId, fn + " " + ln, ":Customer", "DATA",
                        "#818cf8", "ZIP " + zip, custProps));
                nodes.add(new DataNode(ordId, orderCode, ":Order", "DATA",
                        "#10b981", "$" + String.format("%.2f", total), ordProps));

                rels.add(new DataRelationship("r" + relSeq++, "up-schema", custId, "SYNTHESIZES"));
                rels.add(new DataRelationship("r" + relSeq++, custId, ordId, "PLACES_ORDER"));
                rels.add(new DataRelationship("r" + relSeq++, "data-prod-" + (prodIdx + 1), ordId, "INCLUDED_IN"));

                coreOrderOrPayloadIds.add(ordId);
                fixtureRecords.add(ordProps);
                gherkin.append(String.format("      | %-12s | %-10s | %-10s | %-24s | $%-5.2f |%n",
                        fn, ln, zip, pr[0], total));
            }

            if (includeFuzz) {
                Map<String, Object> fuzzCust = orderedMap(
                        "firstName", "Renée-José", "lastName", "<script>x</script>",
                        "postalCode", "SW1A 1AA", "type", "Unicode + XSS Boundary");
                nodes.add(new DataNode("data-fuzz-cust", "Unicode/XSS User", ":FuzzCustomer", "DATA",
                        "#f43f5e", "Boundary Edge", fuzzCust));
                rels.add(new DataRelationship("r" + relSeq++, "up-fuzz", "data-fuzz-cust", "MUTATES"));
                fuzzNodeIds.add("data-fuzz-cust");
                fixtureRecords.add(fuzzCust);
                gherkin.append(
                        "      | Renée-José   | <script>x  | SW1A 1AA   | Sauce Labs Backpack      | $32.39 |\n");
            }
        }

        // === TIER 3: DOWNSTREAM CONSUMERS (LIVE FEATURES, FIXTURE, AEGIS REPORT) ===
        List<FeatureSummary> features = (candidateFeatures == null || candidateFeatures.isEmpty())
                ? scanner.scanFeatures()
                : candidateFeatures;
        List<FeatureSummary> matchedFeatures = matchDownstreamFeatures(features, domain);
        List<String> downstreamFeatureIds = new ArrayList<>();

        for (int i = 0; i < matchedFeatures.size(); i++) {
            FeatureSummary f = matchedFeatures.get(i);
            String fId = "down-feat-" + (i + 1);
            downstreamFeatureIds.add(fId);
            nodes.add(new DataNode(
                    fId,
                    f.featureTitle().length() > 26 ? f.featureTitle().substring(0, 24) + "…" : f.featureTitle(),
                    ":Feature",
                    "DOWNSTREAM",
                    "#22c55e",
                    f.scenarios().size() + " scenario(s)",
                    orderedMap("relativePath", f.relativePath(), "capability", f.capability(),
                            "tags", f.tags(), "scenarios", f.scenarios())
            ));
            for (String coreId : coreOrderOrPayloadIds) {
                rels.add(new DataRelationship("r" + relSeq++, coreId, fId, "FEEDS_SCENARIO"));
            }
            for (String fzId : fuzzNodeIds) {
                rels.add(new DataRelationship("r" + relSeq++, fzId, fId, "FUZZ_TESTS"));
            }
        }

        nodes.add(new DataNode(
                "down-fixture",
                fixtureBaseName(domain) + ".json",
                ":JsonFixture",
                "DOWNSTREAM",
                "#eab308",
                fixtureRecords.size() + " records",
                orderedMap("targetPath", "src/test/resources/testdata/" + fixtureBaseName(domain) + ".json",
                        "recordCount", fixtureRecords.size())
        ));
        for (String coreId : coreOrderOrPayloadIds) {
            rels.add(new DataRelationship("r" + relSeq++, coreId, "down-fixture", "SERIALIZES_TO"));
        }

        nodes.add(new DataNode(
                "down-report",
                "Interactive Report",
                ":ReportArtifact",
                "DOWNSTREAM",
                "#a855f7",
                "Living Evidence",
                orderedMap("interactive", "/reports/index.html", "summary", "/reports/executive-summary.html")
        ));
        for (String fId : downstreamFeatureIds) {
            rels.add(new DataRelationship("r" + relSeq++, fId, "down-report", "PUBLISHES_TO"));
        }

        Map<String, Object> fixtureDoc = orderedMap(
                "datasetId", "DS-" + seed,
                "domain", domain,
                "generatedAt", Instant.now().toString(),
                "records", fixtureRecords
        );
        String jsonFixture = GSON.toJson(fixtureDoc);

        DataGraphResponse response = new DataGraphResponse(
                "DS-" + seed,
                domain,
                seed,
                Instant.now().toString(),
                includeFuzz,
                nodes.size(),
                rels.size(),
                nodes,
                rels,
                gherkin.toString(),
                jsonFixture,
                listSavedFixtures()
        );
        this.latestGraph = response;
        return response;
    }

    public Path saveFixture(String rawFilename, String jsonContent) throws IOException {
        if (jsonContent == null || jsonContent.isBlank()) {
            throw new IllegalArgumentException("Fixture JSON content must not be empty.");
        }
        String base = rawFilename == null ? "" : rawFilename.trim().toLowerCase(Locale.ROOT);
        if (base.endsWith(".json")) {
            base = base.substring(0, base.length() - 5);
        }
        base = base.replaceAll("[^a-z0-9_-]+", "_").replaceAll("^_+|_+$", "");
        if (!SAFE_NAME.matcher(base).matches()) {
            base = "synthetic_testdata";
        }

        Path dir = projectRoot.resolve("src/test/resources/testdata").normalize();
        Path target = dir.resolve(base + ".json").normalize();
        if (!target.startsWith(dir)) {
            throw new IllegalArgumentException("Invalid test data fixture path.");
        }
        Files.createDirectories(dir);
        String normalized = jsonContent.endsWith("\n") ? jsonContent : jsonContent + System.lineSeparator();
        Files.writeString(target, normalized, StandardCharsets.UTF_8);
        return projectRoot.relativize(target);
    }

    public List<String> listSavedFixtures() {
        Path dir = projectRoot.resolve("src/test/resources/testdata");
        if (!Files.isDirectory(dir)) {
            return List.of();
        }
        try (Stream<Path> files = Files.list(dir)) {
            return files.filter(p -> Files.isRegularFile(p) && p.toString().endsWith(".json"))
                    .map(p -> p.getFileName().toString())
                    .sorted()
                    .toList();
        } catch (IOException ignored) {
            return List.of();
        }
    }

    private DataGraphResponse withSavedFixtures(DataGraphResponse g) {
        return new DataGraphResponse(
                g.datasetId(), g.domain(), g.seed(), g.generatedAt(), g.fuzzIncluded(),
                g.nodeCount(), g.relationshipCount(), g.nodes(), g.relationships(),
                g.gherkinExamples(), g.jsonFixture(), listSavedFixtures()
        );
    }

    private void persistAutoFixtures(
            DataGraphResponse primary,
            boolean includeAuth,
            boolean includeApi,
            boolean includeEcommerce) {
        try {
            saveFixture(fixtureBaseName(primary.domain()), primary.jsonFixture());
            if ("multi-domain".equals(primary.domain())) {
                if (includeEcommerce) {
                    DataGraphResponse ecom = generateInternal(
                            "ecommerce", 2, true, "Auto-synced ecommerce fixture", "",
                            List.of(), false, false, true);
                    saveFixture("ecommerce_fixture", ecom.jsonFixture());
                }
                if (includeAuth) {
                    DataGraphResponse auth = generateInternal(
                            "authentication", 2, true, "Auto-synced auth fixture", "",
                            List.of(), true, false, false);
                    saveFixture("authentication_fixture", auth.jsonFixture());
                }
                if (includeApi) {
                    DataGraphResponse api = generateInternal(
                            "api", 2, true, "Auto-synced api fixture", "",
                            List.of(), false, true, false);
                    saveFixture("api_fixture", api.jsonFixture());
                }
            }
        } catch (IOException ignored) {
            // Non-fatal auto-persistence error
        }
    }

    private static List<FeatureSummary> filterFeaturesByTag(List<FeatureSummary> all, String tagFilter) {
        if (tagFilter == null || tagFilter.isBlank()) {
            return all;
        }
        String cleaned = tagFilter.trim();
        if (cleaned.startsWith("not ") || cleaned.contains(" and ") || cleaned.contains(" or ")) {
            return all;
        }
        String needle = cleaned.toLowerCase(Locale.ROOT);
        List<FeatureSummary> matched = new ArrayList<>();
        for (FeatureSummary f : all) {
            boolean hit = f.tags().stream().anyMatch(t -> t.equalsIgnoreCase(needle));
            if (hit) {
                matched.add(f);
            }
        }
        return matched;
    }

    private static List<FeatureSummary> matchDownstreamFeatures(List<FeatureSummary> all, String domain) {
        List<FeatureSummary> matched = new ArrayList<>();
        int limit = "multi-domain".equals(domain) ? 6 : 3;
        if ("multi-domain".equals(domain)) {
            Map<String, Boolean> seenCap = new LinkedHashMap<>();
            for (FeatureSummary f : all) {
                String cap = f.capability() == null ? "general" : f.capability().toLowerCase(Locale.ROOT);
                if (!seenCap.containsKey(cap)) {
                    seenCap.put(cap, Boolean.TRUE);
                    matched.add(f);
                    if (matched.size() >= limit) {
                        return matched;
                    }
                }
            }
            for (FeatureSummary f : all) {
                if (!matched.contains(f)) {
                    matched.add(f);
                    if (matched.size() >= limit) {
                        break;
                    }
                }
            }
            return matched;
        }
        for (FeatureSummary f : all) {
            String hay = (f.relativePath() + " " + f.capability() + " " + f.featureTitle()).toLowerCase(Locale.ROOT);
            boolean hit = switch (domain) {
                case "authentication" -> hay.contains("auth") || hay.contains("login")
                        || hay.contains("password") || hay.contains("portal") || hay.contains("synthetic_data");
                case "api" -> hay.contains("api") || hay.contains("microservice") || hay.contains("pokemon");
                default -> hay.contains("synthetic_data") || hay.contains("purchase")
                        || hay.contains("catalog") || hay.contains("shop") || hay.contains("self_healing");
            };
            if (hit) {
                matched.add(f);
            }
            if (matched.size() >= limit) {
                break;
            }
        }
        if (matched.isEmpty() && !all.isEmpty()) {
            matched.add(all.get(0));
        }
        return matched;
    }

    private static String fixtureBaseName(String domain) {
        return "multi-domain".equals(domain) ? "active_synthetic_dataset" : domain + "_fixture";
    }

    private static String normalizeDomain(String raw) {
        if (raw == null || raw.isBlank()) {
            return "ecommerce";
        }
        String lower = raw.trim().toLowerCase(Locale.ROOT);
        if (lower.contains("multi") || lower.contains("all") || lower.contains("auto")) {
            return "multi-domain";
        }
        if (lower.contains("auth") || lower.contains("pass") || lower.contains("login")) {
            return "authentication";
        }
        if (lower.contains("api") || lower.contains("micro")) {
            return "api";
        }
        return "ecommerce";
    }

    private static String domainTitle(String domain) {
        return switch (domain) {
            case "multi-domain" -> "Multi-Domain Suite";
            case "authentication" -> "Auth & Security";
            case "api" -> "API & Microservices";
            default -> "E-Commerce Checkout";
        };
    }

    private static Map<String, Object> orderedMap(Object... kv) {
        Map<String, Object> map = new LinkedHashMap<>();
        for (int i = 0; i + 1 < kv.length; i += 2) {
            map.put(String.valueOf(kv[i]), kv[i + 1]);
        }
        return map;
    }
}
