package automation.stepdefinitions;

import automation.browser.BrowserSession;
import automation.healing.SelfHealingBy;
import io.cucumber.java.en.Given;
import io.cucumber.java.en.Then;
import io.cucumber.java.en.When;
import org.openqa.selenium.By;
import org.openqa.selenium.JavascriptExecutor;
import org.openqa.selenium.StaleElementReferenceException;
import org.openqa.selenium.WebDriver;
import org.openqa.selenium.WebElement;
import org.openqa.selenium.support.ui.ExpectedConditions;
import org.openqa.selenium.support.ui.Select;
import org.openqa.selenium.support.ui.WebDriverWait;

import java.time.Duration;
import java.util.List;
import java.util.Locale;

import static org.junit.jupiter.api.Assertions.assertTrue;

public class UniversalWebSteps {

    private static final Duration WAIT_TIMEOUT = Duration.ofSeconds(10);

    @Given("{actor} opens {string}")
    public void actorOpensUrl(String actor, String url) {
        WebDriver driver = BrowserSession.getOrCreate();
        driver.get(resolveUrl(url));
    }

    @Given("{actor} opens recorded URL {string}")
    public void actorOpensRecordedUrl(String actor, String url) {
        actorOpensUrl(actor, url);
    }

    @When("{actor} enters {string} into {string}")
    public void actorEntersTextIntoField(String actor, String value, String fieldLabel) {
        WebDriver driver = BrowserSession.getOrCreate();
        WebDriverWait wait = newWait(driver);
        WebElement input = wait.until(d -> findInputElement(d, fieldLabel));
        input.clear();
        input.sendKeys(value);
    }

    @When("{actor} types {string} into recorded selector {string}")
    public void actorTypesIntoRecordedSelector(String actor, String value, String selector) {
        WebDriver driver = BrowserSession.getOrCreate();
        WebDriverWait wait = newWait(driver);
        By targetBy = SelfHealingBy.forTarget(selector, By.cssSelector(selector));
        WebElement field = wait.until(ExpectedConditions.visibilityOfElementLocated(targetBy));
        field.clear();
        field.sendKeys(value);
    }

    @When("{actor} enters {string} into {string} using locator {string}")
    public void actorEntersTextUsingLocator(String actor, String value, String fieldLabel, String locator) {
        WebDriver driver = BrowserSession.getOrCreate();
        WebDriverWait wait = newWait(driver);
        By targetBy = SelfHealingBy.forTarget(fieldLabel, By.cssSelector(locator));
        WebElement field = wait.until(ExpectedConditions.visibilityOfElementLocated(targetBy));
        field.clear();
        field.sendKeys(value);
    }

    @When("{actor} clicks {string}")
    public void actorClicksControl(String actor, String label) {
        WebDriver driver = BrowserSession.getOrCreate();
        WebDriverWait wait = newWait(driver);
        WebElement target = wait.until(d -> findClickableElement(d, label));
        try {
            target.click();
        } catch (RuntimeException ex) {
            ((JavascriptExecutor) driver).executeScript("arguments[0].click();", target);
        }
    }

    @When("{actor} clicks recorded selector {string}")
    public void actorClicksRecordedSelector(String actor, String selector) {
        WebDriver driver = BrowserSession.getOrCreate();
        WebDriverWait wait = newWait(driver);
        By targetBy = SelfHealingBy.forTarget(selector, By.cssSelector(selector));
        WebElement target = wait.until(ExpectedConditions.elementToBeClickable(targetBy));
        try {
            target.click();
        } catch (RuntimeException ex) {
            ((JavascriptExecutor) driver).executeScript("arguments[0].click();", target);
        }
    }

    @When("{actor} clicks {string} using locator {string}")
    public void actorClicksUsingLocator(String actor, String label, String locator) {
        WebDriver driver = BrowserSession.getOrCreate();
        WebDriverWait wait = newWait(driver);
        By targetBy = SelfHealingBy.forTarget(label, By.cssSelector(locator));
        WebElement target = wait.until(ExpectedConditions.elementToBeClickable(targetBy));
        try {
            target.click();
        } catch (RuntimeException ex) {
            ((JavascriptExecutor) driver).executeScript("arguments[0].click();", target);
        }
    }

    @When("{actor} selects {string} from {string}")
    public void actorSelectsOption(String actor, String optionText, String fieldLabel) {
        WebDriver driver = BrowserSession.getOrCreate();
        WebDriverWait wait = newWait(driver);
        WebElement selectEl = wait.until(d -> findSelectElement(d, fieldLabel));
        selectOptionByTextOrValue(selectEl, optionText);
    }

    @When("{actor} selects {string} in recorded selector {string}")
    public void actorSelectsInRecordedSelector(String actor, String optionText, String selector) {
        WebDriver driver = BrowserSession.getOrCreate();
        WebDriverWait wait = newWait(driver);
        WebElement selectEl = wait.until(ExpectedConditions.visibilityOfElementLocated(By.cssSelector(selector)));
        selectOptionByTextOrValue(selectEl, optionText);
    }

    @Then("the URL should contain {string}")
    public void urlShouldContain(String expectedFragment) {
        WebDriver driver = BrowserSession.getOrCreate();
        WebDriverWait wait = newWait(driver);
        String needle = expectedFragment.toLowerCase(Locale.ROOT);
        boolean matched = wait.until(d -> {
            String current = d.getCurrentUrl();
            return current != null && current.toLowerCase(Locale.ROOT).contains(needle);
        });
        assertTrue(matched, "Expected URL to contain '" + expectedFragment + "' but was: " + driver.getCurrentUrl());
    }

    @Then("the recorded browser URL should contain {string}")
    public void recordedUrlShouldContain(String expectedFragment) {
        urlShouldContain(expectedFragment);
    }

    @Then("{actor} should see {string}")
    public void actorShouldSeeText(String actor, String expectedText) {
        WebDriver driver = BrowserSession.getOrCreate();
        WebDriverWait wait = newWait(driver);
        String needle = expectedText.trim().toLowerCase(Locale.ROOT);
        boolean visible = wait.until(d -> pageContainsText(d, needle));
        assertTrue(visible, "Expected page to display text containing '" + expectedText + "'");
    }

    @Then("{actor} should see text {string} on the page")
    public void actorShouldSeeTextOnPage(String actor, String expectedText) {
        actorShouldSeeText(actor, expectedText);
    }

    private static WebDriverWait newWait(WebDriver driver) {
        WebDriverWait wait = new WebDriverWait(driver, WAIT_TIMEOUT);
        wait.ignoring(StaleElementReferenceException.class);
        return wait;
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
        if (rawUrl == null || rawUrl.isBlank()) {
            return resolveBaseUrl();
        }
        String trimmed = rawUrl.trim();
        if (trimmed.startsWith("http://") || trimmed.startsWith("https://")) {
            return trimmed;
        }
        String base = resolveBaseUrl();
        return trimmed.startsWith("/") ? base + trimmed : base + "/" + trimmed;
    }

    private static boolean pageContainsText(WebDriver driver, String needleLower) {
        try {
            String bodyText = driver.findElement(By.tagName("body")).getText();
            if (bodyText != null && bodyText.toLowerCase(Locale.ROOT).contains(needleLower)) {
                return true;
            }
            String title = driver.getTitle();
            return title != null && title.toLowerCase(Locale.ROOT).contains(needleLower);
        } catch (RuntimeException ignored) {
            return false;
        }
    }

    private static WebElement findInputElement(WebDriver driver, String rawLabel) {
        String label = rawLabel == null ? "" : rawLabel.trim();
        String lower = label.toLowerCase(Locale.ROOT);

        WebElement direct = tryCss(driver, label);
        if (direct != null && direct.isDisplayed()) {
            return direct;
        }

        List<WebElement> labels = driver.findElements(By.tagName("label"));
        for (WebElement lbl : labels) {
            if (matchesText(lbl.getText(), lower)) {
                String forId = lbl.getAttribute("for");
                if (forId != null && !forId.isBlank()) {
                    List<WebElement> targets = driver.findElements(By.id(forId));
                    for (WebElement t : targets) {
                        if (t.isDisplayed()) {
                            return t;
                        }
                    }
                }
                List<WebElement> nested = lbl.findElements(By.cssSelector("input, textarea, select"));
                for (WebElement n : nested) {
                    if (n.isDisplayed()) {
                        return n;
                    }
                }
            }
        }

        List<WebElement> inputs = driver.findElements(By.cssSelector("input, textarea"));
        WebElement partial = null;
        for (WebElement el : inputs) {
            if (!el.isDisplayed()) {
                continue;
            }
            String type = safeLower(el.getAttribute("type"));
            if ("hidden".equals(type) || "submit".equals(type) || "button".equals(type)) {
                continue;
            }
            if (matchesAttributeExact(el, lower)) {
                return el;
            }
            if (partial == null && matchesAttributePartial(el, lower)) {
                partial = el;
            }
        }
        return partial;
    }

    private static WebElement findSelectElement(WebDriver driver, String rawLabel) {
        String label = rawLabel == null ? "" : rawLabel.trim();
        String lower = label.toLowerCase(Locale.ROOT);

        WebElement direct = tryCss(driver, label);
        if (direct != null && "select".equalsIgnoreCase(direct.getTagName())) {
            return direct;
        }

        List<WebElement> selects = driver.findElements(By.tagName("select"));
        for (WebElement sel : selects) {
            if (!sel.isDisplayed()) {
                continue;
            }
            if (matchesAttributeExact(sel, lower) || matchesAttributePartial(sel, lower)) {
                return sel;
            }
        }
        for (WebElement sel : selects) {
            if (sel.isDisplayed()) {
                return sel;
            }
        }
        return null;
    }

    private static WebElement findClickableElement(WebDriver driver, String rawLabel) {
        String label = rawLabel == null ? "" : rawLabel.trim();
        String lower = label.toLowerCase(Locale.ROOT);

        WebElement direct = tryCss(driver, label);
        if (direct != null && direct.isDisplayed()) {
            return direct;
        }

        String selector = "button, a, input[type='submit'], input[type='button'], [role='button'], label";
        List<WebElement> candidates = driver.findElements(By.cssSelector(selector));
        WebElement partial = null;
        for (WebElement el : candidates) {
            if (!el.isDisplayed()) {
                continue;
            }
            String text = safeLower(el.getText());
            String value = safeLower(el.getAttribute("value"));
            String title = safeLower(el.getAttribute("title"));
            String aria = safeLower(el.getAttribute("aria-label"));
            String id = safeLower(el.getAttribute("id"));
            String dataTest = safeLower(el.getAttribute("data-test"));

            if (text.equals(lower) || value.equals(lower) || title.equals(lower)
                    || aria.equals(lower) || id.equals(lower) || dataTest.equals(lower)) {
                return el;
            }
            if (partial == null && (text.contains(lower) || value.contains(lower)
                    || title.contains(lower) || aria.contains(lower) || id.contains(lower))) {
                partial = el;
            }
        }
        return partial;
    }

    private static void selectOptionByTextOrValue(WebElement selectEl, String optionText) {
        Select select = new Select(selectEl);
        try {
            select.selectByVisibleText(optionText);
            return;
        } catch (RuntimeException ignored) {
            // Fall through to value or case-insensitive match
        }
        try {
            select.selectByValue(optionText);
            return;
        } catch (RuntimeException ignored) {
            // Fall through to case-insensitive partial text match
        }
        String needle = optionText.trim().toLowerCase(Locale.ROOT);
        for (WebElement opt : select.getOptions()) {
            if (safeLower(opt.getText()).contains(needle) || safeLower(opt.getAttribute("value")).equals(needle)) {
                opt.click();
                return;
            }
        }
        throw new IllegalArgumentException("Could not find option '" + optionText + "' in select element");
    }

    private static WebElement tryCss(WebDriver driver, String candidate) {
        if (candidate.isEmpty()) {
            return null;
        }
        if (!(candidate.startsWith("#") || candidate.startsWith(".") || candidate.startsWith("["))) {
            return null;
        }
        try {
            List<WebElement> found = driver.findElements(By.cssSelector(candidate));
            return found.isEmpty() ? null : found.get(0);
        } catch (RuntimeException ignored) {
            return null;
        }
    }

    private static boolean matchesText(String raw, String lowerNeedle) {
        String text = safeLower(raw);
        return !text.isEmpty() && (text.equals(lowerNeedle) || text.contains(lowerNeedle));
    }

    private static boolean matchesAttributeExact(WebElement el, String lower) {
        return safeLower(el.getAttribute("id")).equals(lower)
                || safeLower(el.getAttribute("name")).equals(lower)
                || safeLower(el.getAttribute("placeholder")).equals(lower)
                || safeLower(el.getAttribute("aria-label")).equals(lower)
                || safeLower(el.getAttribute("data-test")).equals(lower);
    }

    private static boolean matchesAttributePartial(WebElement el, String lower) {
        return safeLower(el.getAttribute("id")).contains(lower)
                || safeLower(el.getAttribute("name")).contains(lower)
                || safeLower(el.getAttribute("placeholder")).contains(lower)
                || safeLower(el.getAttribute("aria-label")).contains(lower)
                || safeLower(el.getAttribute("data-test")).contains(lower);
    }

    private static String safeLower(String raw) {
        return raw == null ? "" : raw.trim().toLowerCase(Locale.ROOT);
    }
}
