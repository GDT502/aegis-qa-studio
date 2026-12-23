package automation.stepdefinitions;

import automation.quality.AccessibilityAudit;
import automation.quality.AccessibilityAudit.AuditSummary;
import automation.quality.VisualRegressionCheck;
import automation.quality.VisualRegressionCheck.VisualResult;
import io.cucumber.java.en.Then;
import net.serenitybdd.screenplay.Actor;
import net.serenitybdd.screenplay.abilities.BrowseTheWeb;
import org.openqa.selenium.WebDriver;

import java.io.IOException;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

public class QualityGateSteps {

    @Then("{actor} should find zero critical WCAG accessibility violations on the {string} page")
    public void verifyAccessibilityOnPage(Actor actor, String pageName) {
        WebDriver driver = BrowseTheWeb.as(actor).getDriver();
        AuditSummary summary = AccessibilityAudit.runOn(driver, pageName);
        assertEquals(0, summary.criticalCount(),
                "Critical WCAG violations on " + pageName + ": " + summary.violations());
    }

    @Then("the {string} page layout should match its visual baseline within {double} percent")
    public void verifyVisualBaseline(String pageKey, double maxDiffPercent) throws IOException {
        WebDriver driver = net.thucydides.core.webdriver.ThucydidesWebDriverSupport.getDriver();
        VisualResult result = VisualRegressionCheck.captureAndCompare(driver, pageKey, maxDiffPercent);
        assertTrue(result.diffPercent() <= maxDiffPercent, result.message());
    }
}
