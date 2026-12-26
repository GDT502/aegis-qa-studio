package automation.analyst;

import automation.analyst.StoryImportValidationService.ImportValidationReport;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.Base64;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class StoryImportValidationTest {

    @Test
    void roundTripsGeneratedExcelXlsxTemplateWithFullValidation() throws Exception {
        byte[] xlsx = StoryImportValidationService.generateSampleXlsxTemplate();
        assertTrue(xlsx.length > 200);
        String b64 = Base64.getEncoder().encodeToString(xlsx);

        ImportValidationReport report = StoryImportValidationService.parseAndValidateSpreadsheet(
                "sprint_stories.xlsx", b64, null);

        assertTrue(report.uploadComplete());
        assertEquals("EXCEL_XLSX", report.sourceType());
        assertEquals("PASSED", report.overallStatus());
        assertEquals(3, report.totalRows());
        assertEquals(3, report.validCount());
        assertEquals(0, report.invalidCount());
        assertFalse(report.checksumShort().isBlank());
        assertEquals("BOOK-401", report.stories().get(0).storyId());
        assertTrue(report.stories().get(0).acceptanceCriteria().contains("Travel"));
    }

    @Test
    void flagsMissingAcsInvalidUrlsDuplicatesAndCorruptFiles() {
        String csv = String.join("\n",
                "Story ID,Summary,Target URL,Capability,Sprint Stage,Acceptance Criteria",
                "QA-1,Valid login,https://example.com,auth,ready-for-qa,"
                        + "\"Given I open \"\"https://example.com\"\" Then I should see \"\"Home\"\"\"",
                "QA-1,Duplicate ID missing URL,,auth,in-dev,\"Short AC\"",
                "QA-3,Broken row,ftp://bad.example.com,auth,in-dev,\"\""
        );
        ImportValidationReport report = StoryImportValidationService.parseAndValidateSpreadsheet(
                "mixed.csv", null, csv);

        assertTrue(report.uploadComplete());
        assertEquals("PARTIAL", report.overallStatus());
        assertEquals(3, report.totalRows());
        assertEquals(1, report.validCount());
        assertEquals(1, report.warningCount());
        assertEquals(1, report.invalidCount());
        assertEquals("INVALID", report.stories().get(2).validationStatus());

        ImportValidationReport corrupt = StoryImportValidationService.parseAndValidateSpreadsheet(
                "broken.xlsx", Base64.getEncoder().encodeToString("not-a-zip".getBytes(StandardCharsets.UTF_8)), null);
        assertFalse(corrupt.uploadComplete());
        assertEquals("FAILED", corrupt.overallStatus());
    }

    @Test
    void validatesLiveJiraAuthAdfTicketsAndJqlSearch() throws Exception {
        HttpServer mockJira = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        String expectedAuth = "Basic " + Base64.getEncoder()
                .encodeToString("qa@team.io:secret-token".getBytes(StandardCharsets.UTF_8));

        mockJira.createContext("/rest/api/3/myself", ex -> {
            String auth = ex.getRequestHeaders().getFirst("Authorization");
            if (!expectedAuth.equals(auth)) {
                send(ex, 401, "{\"message\":\"Unauthorized\"}");
                return;
            }
            send(ex, 200, "{\"displayName\":\"Graham QA Lead\"}");
        });

        String issueJson = """
                {
                  "key": "SHOP-777",
                  "fields": {
                    "summary": "Verify Bookstore Travel Category",
                    "status": { "name": "Ready for QA" },
                    "labels": ["shopping"],
                    "description": {
                      "type": "doc",
                      "version": 1,
                      "content": [
                        {
                          "type": "paragraph",
                          "content": [{ "type": "text", "text": "1. Open Travel category" }]
                        },
                        {
                          "type": "bulletList",
                          "content": [
                            { "type": "listItem", "content": [
                              { "type": "paragraph", "content": [
                                { "type": "text", "text": "Given I open \\"https://books.toscrape.com/\\"" }
                              ]}
                            ]},
                            { "type": "listItem", "content": [
                              { "type": "paragraph", "content": [
                                { "type": "text", "text": "When I click \\"Travel\\" Then I should see \\"Travel\\"" }
                              ]}
                            ]}
                          ]
                        }
                      ]
                    }
                  }
                }
                """;

        mockJira.createContext("/rest/api/3/issue/SHOP-777", ex -> send(ex, 200, issueJson));
        mockJira.createContext("/rest/api/3/issue/MISSING-1",
                ex -> send(ex, 404, "{\"errorMessages\":[\"Not Found\"]}"));
        mockJira.createContext("/rest/api/3/search/jql", ex -> send(ex, 200, "{\"issues\":[" + issueJson + "]}"));
        mockJira.start();

        try {
            String baseUrl = "http://127.0.0.1:" + mockJira.getAddress().getPort();

            ImportValidationReport authOk = StoryImportValidationService.testJiraConnection(
                    baseUrl, "qa@team.io", "secret-token");
            assertEquals("PASSED", authOk.overallStatus());
            assertTrue(authOk.checks().stream().anyMatch(c -> c.detail().contains("Graham QA Lead")));

            ImportValidationReport authBad = StoryImportValidationService.testJiraConnection(
                    baseUrl, "qa@team.io", "wrong");
            assertEquals("FAILED", authBad.overallStatus());
            assertTrue(authBad.checks().stream().anyMatch(c -> c.detail().contains("401")));

            ImportValidationReport single = StoryImportValidationService.fetchAndValidateJiraTickets(
                    baseUrl, "qa@team.io", "secret-token", "key", "SHOP-777", false);
            assertEquals("PASSED", single.overallStatus());
            assertEquals(1, single.validCount());
            assertEquals("SHOP-777", single.stories().get(0).storyId());
            assertEquals("ready-for-qa", single.stories().get(0).stage());
            assertEquals("https://books.toscrape.com", single.stories().get(0).targetUrl());
            assertTrue(single.stories().get(0).acceptanceCriteria().contains("When I click \"Travel\""));

            ImportValidationReport jql = StoryImportValidationService.fetchAndValidateJiraTickets(
                    baseUrl, "qa@team.io", "secret-token", "jql", "project = SHOP", false);
            assertEquals("PASSED", jql.overallStatus());
            assertEquals(1, jql.totalRows());

            ImportValidationReport notFound = StoryImportValidationService.fetchAndValidateJiraTickets(
                    baseUrl, "qa@team.io", "secret-token", "key", "MISSING-1", false);
            assertEquals("FAILED", notFound.overallStatus());
            assertTrue(notFound.checks().stream().anyMatch(c -> c.detail().contains("404")));
        } finally {
            mockJira.stop(0);
        }
    }

    @Test
    void exposesImportTemplateSpreadsheetAndDemoJiraEndpoints(@TempDir Path tempRoot) throws Exception {
        TestAnalystApp app = new TestAnalystApp(tempRoot);
        int port = app.start(0);
        try {
            HttpClient http = HttpClient.newHttpClient();
            String base = "http://127.0.0.1:" + port;

            HttpResponse<byte[]> xlsxRes = http.send(
                    HttpRequest.newBuilder(URI.create(base + "/api/import/template?format=xlsx")).GET().build(),
                    HttpResponse.BodyHandlers.ofByteArray());
            assertEquals(200, xlsxRes.statusCode());
            assertEquals('P', (char) xlsxRes.body()[0]);
            assertEquals('K', (char) xlsxRes.body()[1]);

            HttpResponse<byte[]> multiRes = http.send(
                    HttpRequest.newBuilder(URI.create(base + "/api/import/template?format=multisprint")).GET().build(),
                    HttpResponse.BodyHandlers.ofByteArray());
            assertEquals(200, multiRes.statusCode());
            assertEquals('P', (char) multiRes.body()[0]);
            assertEquals('K', (char) multiRes.body()[1]);
            String multiB64 = Base64.getEncoder().encodeToString(multiRes.body());
            HttpResponse<String> multiUpload = http.send(
                    HttpRequest.newBuilder(URI.create(base + "/api/import/spreadsheet"))
                            .header("Content-Type", "application/json")
                            .POST(HttpRequest.BodyPublishers.ofString(
                                    "{\"filename\":\"multisprint.xlsx\",\"contentBase64\":\"" + multiB64 + "\"}"))
                            .build(),
                    HttpResponse.BodyHandlers.ofString());
            assertEquals(200, multiUpload.statusCode());
            assertTrue(multiUpload.body().contains("\"overallStatus\": \"PASSED\""));
            assertTrue(multiUpload.body().contains("FLAKY-501"));
            assertTrue(multiUpload.body().contains("HEAL-304"));

            String b64 = Base64.getEncoder().encodeToString(xlsxRes.body());
            HttpResponse<String> uploadRes = http.send(
                    HttpRequest.newBuilder(URI.create(base + "/api/import/spreadsheet"))
                            .header("Content-Type", "application/json")
                            .POST(HttpRequest.BodyPublishers.ofString(
                                    "{\"filename\":\"template.xlsx\",\"contentBase64\":\"" + b64 + "\"}"))
                            .build(),
                    HttpResponse.BodyHandlers.ofString());
            assertEquals(200, uploadRes.statusCode());
            assertTrue(uploadRes.body().contains("\"overallStatus\": \"PASSED\""));
            assertTrue(uploadRes.body().contains("BOOK-401"));

            HttpResponse<String> demoJira = http.send(
                    HttpRequest.newBuilder(URI.create(base + "/api/import/jira"))
                            .header("Content-Type", "application/json")
                            .POST(HttpRequest.BodyPublishers.ofString("{\"action\":\"fetch\",\"demoMode\":true}"))
                            .build(),
                    HttpResponse.BodyHandlers.ofString());
            assertEquals(200, demoJira.statusCode());
            assertTrue(demoJira.body().contains("JIRA_DEMO"));
            assertTrue(demoJira.body().contains("PORTAL-502"));

            String batchJson = """
                    {
                      "engine": "playwright-ts",
                      "autoRun": false,
                      "stories": [
                        {
                          "storyId": "BOOK-101",
                          "title": "Browse Travel",
                          "targetUrl": "https://books.toscrape.com",
                          "capability": "catalog",
                          "stage": "ready-for-qa",
                          "acceptanceCriteria": "1. Open Travel\\n* Given I open \\"/\\"\\n* When I click \\"Travel\\""
                        },
                        {
                          "storyId": "API-401",
                          "title": "Fetch Pikachu",
                          "targetUrl": "https://pokeapi.co",
                          "capability": "api",
                          "stage": "ready-for-qa",
                          "acceptanceCriteria": "1. API\\n* When GET \\"/api/v2/pokemon/pikachu\\"\\n* Then HTTP 200"
                        },
                        {
                          "storyId": "ERR-1",
                          "title": "Empty AC",
                          "targetUrl": "https://books.toscrape.com",
                          "capability": "catalog",
                          "stage": "in-dev",
                          "acceptanceCriteria": ""
                        }
                      ]
                    }
                    """;
            HttpResponse<String> batchRes = http.send(
                    HttpRequest.newBuilder(URI.create(base + "/api/autopilot/batch"))
                            .header("Content-Type", "application/json")
                            .POST(HttpRequest.BodyPublishers.ofString(batchJson))
                            .build(),
                    HttpResponse.BodyHandlers.ofString());
            assertEquals(200, batchRes.statusCode());
            assertTrue(batchRes.body().contains("\"savedCount\": 2"));
            assertTrue(batchRes.body().contains("\"skippedCount\": 1"));
            assertTrue(batchRes.body().contains("@autopilot_batch_"));
        } finally {
            app.stop();
        }
    }

    private static void send(com.sun.net.httpserver.HttpExchange ex, int status, String json)
            throws java.io.IOException {
        byte[] b = json.getBytes(StandardCharsets.UTF_8);
        ex.getResponseHeaders().set("Content-Type", "application/json; charset=UTF-8");
        ex.sendResponseHeaders(status, b.length);
        try (OutputStream out = ex.getResponseBody()) {
            out.write(b);
        }
    }
}
