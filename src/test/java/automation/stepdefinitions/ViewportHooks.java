package automation.stepdefinitions;

import io.cucumber.java.AfterStep;
import net.thucydides.core.webdriver.ThucydidesWebDriverSupport;
import org.openqa.selenium.Dimension;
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
        if (!ThucydidesWebDriverSupport.isDriverInstantiated()) {
            return;
        }
        WebDriver driver = ThucydidesWebDriverSupport.getDriver();
        if (driver == null) {
            return;
        }
        Dimension target = switch (viewport) {
            case "mobile" -> new Dimension(390, 844);
            case "tablet" -> new Dimension(768, 1024);
            default -> new Dimension(1440, 900);
        };
        try {
            driver.manage().window().setSize(target);
            resizedForScenario = true;
        } catch (RuntimeException ignored) {
            // Driver may not support resize yet
        }
    }
}
