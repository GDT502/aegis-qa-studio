package automation.stepdefinitions;

import automation.browser.BrowserSession;
import io.cucumber.java.AfterStep;
import org.openqa.selenium.WebDriver;

import java.util.Locale;

public class ViewportHooks {

    private boolean resizedForScenario;

    @AfterStep
    public void ensureConfiguredViewport() {
        if (resizedForScenario) {
            return;
        }
        String viewport = System.getProperty("test.viewport", "desktop").trim().toLowerCase(Locale.ROOT);
        if ("desktop".equals(viewport) || viewport.isBlank()) {
            resizedForScenario = true;
            return;
        }
        if (!BrowserSession.isOpen()) {
            return;
        }
        WebDriver driver = BrowserSession.currentDriver();
        if (driver == null) {
            return;
        }
        BrowserSession.applyViewport(driver);
        resizedForScenario = true;
    }
}
