package automation.analyst;

import automation.analyst.BrowserRecorderService.RecorderSnapshot;
import automation.analyst.CloudDeploymentPackService.BlueprintPackSnapshot;
import automation.analyst.CloudDeploymentPackService.CloudBlueprint;
import automation.analyst.CloudGridProfileService.CloudGridSnapshot;
import automation.analyst.MultiFrameworkCodegenService.GeneratedCodeArtifact;
import automation.analyst.UniversalReportImporter.ImportedReportSummary;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class UniversalPlatformTest {

    @Test
    void multiFrameworkCodegenSupportsPlaywrightCypressPytestAndKarate() {
        String gherkin = """
                Feature: Checkout subtotal
                  Scenario: Logged in shopper verifies total
                    Given Sarah is logged in as "a standard user"
                    Then she should see "Thank you for your order!"
                """;
        String devHooks = "<button data-test='finish'>Finish</button>";

        GeneratedCodeArtifact pw = MultiFrameworkCodegenService.generateFromGherkin(
                "playwright-ts", gherkin, "https://www.saucedemo.com", devHooks);
        assertTrue(pw.filename().endsWith(".spec.ts"));
        assertTrue(pw.code().contains("@playwright/test"));
        assertTrue(pw.code().contains("data-test=\"finish\""));

        GeneratedCodeArtifact cy = MultiFrameworkCodegenService.generateFromGherkin(
                "cypress-js", gherkin, "https://www.saucedemo.com", devHooks);
        assertTrue(cy.filename().endsWith(".cy.js"));
        assertTrue(cy.code().contains("cy.visit("));

        GeneratedCodeArtifact py = MultiFrameworkCodegenService.generateFromGherkin(
                "pytest-playwright", gherkin, "https://www.saucedemo.com", devHooks);
        assertTrue(py.filename().endsWith(".py"));
        assertTrue(py.code().contains("playwright.sync_api"));

        GeneratedCodeArtifact karate = MultiFrameworkCodegenService.generateFromGherkin(
                "karate-api", gherkin, "https://www.saucedemo.com", "");
        assertTrue(karate.code().contains("When method GET"));

        BrowserRecorderService rec = new BrowserRecorderService(Path.of(""));
        RecorderSnapshot sample = rec.recordSampleCheckoutFlow("https://www.saucedemo.com");
        GeneratedCodeArtifact recPw = MultiFrameworkCodegenService.generateFromRecordedActions(
                "playwright-ts", "https://www.saucedemo.com", sample.actions());
        assertTrue(recPw.code().contains("page.locator("));
        assertTrue(recPw.code().contains("standard_user"));
    }

    @Test
    void cloudGridServiceManagesProvidersAndGeneratesCliFlags(@TempDir Path tempDir) {
        CloudGridProfileService service = new CloudGridProfileService(tempDir);
        CloudGridSnapshot initial = service.snapshot();
        assertEquals(5, initial.providers().size());
        assertEquals(5, initial.matrices().size());

        CloudGridSnapshot bs = service.select("browserstack", "ios-safari", null);
        assertEquals("browserstack", bs.activeProviderId());
        assertTrue(bs.resolvedCliFlags().contains("hub-cloud.browserstack.com/wd/hub"));
        assertTrue(bs.resolvedCliFlags().contains("safari"));

        CloudGridSnapshot sauce = service.select("saucelabs", "win11-edge", null);
        assertTrue(sauce.resolvedCliFlags().contains("saucelabs.com/wd/hub"));
        assertTrue(sauce.resolvedCliFlags().contains("edge"));
    }

    @Test
    void universalReportImporterParsesJunitXmlCucumberJsonAndPlaywrightJson() {
        String xml = """
                <testsuite name="Playwright">
                  <testcase classname="auth.spec.ts" name="login succeeds" time="0.5"/>
                  <testcase classname="cart.spec.ts" name="promo fails" time="1.2">
                    <failure message="Expected discount badge"/>
                  </testcase>
                  <testcase classname="wip.spec.ts" name="pending" time="0.0"><skipped/></testcase>
                </testsuite>
                """;
        ImportedReportSummary junit = UniversalReportImporter.importRaw(xml, "pw-junit.xml");
        assertEquals("JUnit XML", junit.detectedFormat());
        assertEquals(3, junit.total());
        assertEquals(1, junit.passed());
        assertEquals(1, junit.failed());
        assertEquals(1, junit.skipped());

        String cukeJson = """
                [{"name":"Checkout","elements":[
                  {"name":"Happy path","steps":[{"result":{"status":"passed","duration":100000000}}]},
                  {"name":"Broken step","steps":[{"result":{"status":"failed","error_message":"Boom"}}]}
                ]}]
                """;
        ImportedReportSummary cuke = UniversalReportImporter.importRaw(cukeJson, "cucumber.json");
        assertEquals("Cucumber JSON", cuke.detectedFormat());
        assertEquals(2, cuke.total());
        assertEquals(1, cuke.passed());
        assertEquals(1, cuke.failed());

        String pwJson = """
                {"suites":[{"title":"checkout.spec.ts","specs":[
                  {"title":"adds backpack","ok":true,"tests":[{"results":[{"duration":850}]}]}
                ]}]}
                """;
        ImportedReportSummary pw = UniversalReportImporter.importRaw(pwJson, "pw.json");
        assertEquals("Playwright JSON", pw.detectedFormat());
        assertEquals(1, pw.passed());
    }

    @Test
    void cloudDeploymentPackListsAndSavesBlueprints(@TempDir Path tempDir) throws Exception {
        CloudDeploymentPackService service = new CloudDeploymentPackService(tempDir);
        BlueprintPackSnapshot snap = service.listBlueprints();
        assertEquals(6, snap.totalBlueprints());
        assertEquals(0, snap.savedCount());

        CloudBlueprint saved = service.saveBlueprint("aws-ecs");
        assertTrue(saved.savedInRepo());
        assertTrue(Files.isRegularFile(tempDir.resolve("deploy/aws-ecs-task.json")));
        assertEquals(1, service.listBlueprints().savedCount());
    }
}
