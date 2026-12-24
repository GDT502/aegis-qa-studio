package automation.stepdefinitions;

import automation.browser.BrowserSession;
import automation.model.Customer;
import automation.model.OrderSummary;
import automation.model.SortOrder;
import automation.model.UserAccount;
import io.cucumber.java.en.Given;
import io.cucumber.java.en.Then;
import io.cucumber.java.en.When;
import org.openqa.selenium.By;
import org.openqa.selenium.WebDriver;
import org.openqa.selenium.WebElement;
import org.openqa.selenium.support.ui.ExpectedConditions;
import org.openqa.selenium.support.ui.Select;
import org.openqa.selenium.support.ui.WebDriverWait;

import java.math.BigDecimal;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

public class UniversalShopSteps {

    private static final String SAUCEDEMO_URL = "https://www.saucedemo.com/";
    private static final Duration WAIT_TIMEOUT = Duration.ofSeconds(10);

    @Given("{actor} is on the SauceDemo login page")
    public void actorIsOnSauceDemoLoginPage(String actor) {
        WebDriver driver = BrowserSession.getOrCreate();
        driver.get(SAUCEDEMO_URL);
        new WebDriverWait(driver, WAIT_TIMEOUT)
                .until(ExpectedConditions.visibilityOfElementLocated(By.id("login-button")));
    }

    @Given("{actor} is logged in as {account}")
    public void actorIsLoggedInAs(String actor, UserAccount account) {
        actorIsOnSauceDemoLoginPage(actor);
        actorAttemptsToLogIn(actor, account.username(), account.password());
        WebDriver driver = BrowserSession.getOrCreate();
        new WebDriverWait(driver, WAIT_TIMEOUT)
                .until(ExpectedConditions.visibilityOfElementLocated(By.cssSelector(".inventory_list")));
    }

    @When("{actor} attempts to log in with username {string} and password {string}")
    public void actorAttemptsToLogIn(String actor, String username, String password) {
        WebDriver driver = BrowserSession.getOrCreate();
        WebDriverWait wait = new WebDriverWait(driver, WAIT_TIMEOUT);
        WebElement userInput = wait.until(ExpectedConditions.visibilityOfElementLocated(By.id("user-name")));
        WebElement passInput = driver.findElement(By.id("password"));
        userInput.clear();
        if (username != null && !username.isEmpty()) {
            userInput.sendKeys(username);
        }
        passInput.clear();
        if (password != null && !password.isEmpty()) {
            passInput.sendKeys(password);
        }
        driver.findElement(By.id("login-button")).click();
    }

    @Then("{actor} should see the login error {string}")
    public void actorShouldSeeLoginError(String actor, String expectedMessage) {
        WebDriver driver = BrowserSession.getOrCreate();
        WebElement banner = new WebDriverWait(driver, WAIT_TIMEOUT)
                .until(ExpectedConditions.visibilityOfElementLocated(By.cssSelector("[data-test='error']")));
        assertTrue(banner.getText().contains(expectedMessage),
                "Expected login error containing '" + expectedMessage + "' but saw: " + banner.getText());
    }

    @Then("{actor} should see the password input is masked")
    public void actorShouldSeePasswordInputIsMasked(String actor) {
        WebDriver driver = BrowserSession.getOrCreate();
        WebElement passwordField = new WebDriverWait(driver, WAIT_TIMEOUT)
                .until(ExpectedConditions.visibilityOfElementLocated(By.id("password")));
        assertEquals("password", passwordField.getAttribute("type"),
                "Expected password field type attribute to be 'password'");
    }

    @When("{actor} adds {string} to the shopping cart")
    public void actorAddsProductToCart(String actor, String productName) {
        WebDriver driver = BrowserSession.getOrCreate();
        WebDriverWait wait = new WebDriverWait(driver, WAIT_TIMEOUT);
        wait.until(ExpectedConditions.visibilityOfElementLocated(By.cssSelector(".inventory_item")));
        List<WebElement> items = driver.findElements(By.cssSelector(".inventory_item"));
        for (WebElement item : items) {
            String title = item.findElement(By.cssSelector(".inventory_item_name")).getText().trim();
            if (title.equalsIgnoreCase(productName.trim())) {
                item.findElement(By.cssSelector("button")).click();
                return;
            }
        }
        throw new IllegalArgumentException("Could not find product in catalog: " + productName);
    }

    @When("{actor} opens the shopping cart")
    public void actorOpensShoppingCart(String actor) {
        WebDriver driver = BrowserSession.getOrCreate();
        new WebDriverWait(driver, WAIT_TIMEOUT)
                .until(ExpectedConditions.elementToBeClickable(By.cssSelector(".shopping_cart_link")))
                .click();
    }

    @When("{actor} proceeds to checkout")
    public void actorProceedsToCheckout(String actor) {
        WebDriver driver = BrowserSession.getOrCreate();
        new WebDriverWait(driver, WAIT_TIMEOUT)
                .until(ExpectedConditions.elementToBeClickable(By.id("checkout")))
                .click();
    }

    @When("{actor} submits checkout details:")
    public void actorSubmitsCheckoutDetailsTable(String actor, List<Customer> customers) {
        assertFalse(customers.isEmpty(), "Checkout details table must contain at least one customer");
        Customer customer = customers.get(0);
        actorSubmitsCheckoutDetails(actor, customer.firstName(), customer.lastName(), customer.postalCode());
    }

    @When("{actor} submits checkout details with first name {string}, last name {string}, and postal code {string}")
    public void actorSubmitsCheckoutDetails(
            String actor, String firstName, String lastName, String postalCode) {
        WebDriver driver = BrowserSession.getOrCreate();
        WebDriverWait wait = new WebDriverWait(driver, WAIT_TIMEOUT);
        WebElement firstInput = wait.until(ExpectedConditions.visibilityOfElementLocated(By.id("first-name")));
        WebElement lastInput = driver.findElement(By.id("last-name"));
        WebElement postalInput = driver.findElement(By.id("postal-code"));

        firstInput.clear();
        if (firstName != null && !firstName.isEmpty()) {
            firstInput.sendKeys(firstName);
        }
        lastInput.clear();
        if (lastName != null && !lastName.isEmpty()) {
            lastInput.sendKeys(lastName);
        }
        postalInput.clear();
        if (postalCode != null && !postalCode.isEmpty()) {
            postalInput.sendKeys(postalCode);
        }
        driver.findElement(By.id("continue")).click();
    }

    @When("{actor} confirms the order")
    public void actorConfirmsOrder(String actor) {
        WebDriver driver = BrowserSession.getOrCreate();
        new WebDriverWait(driver, WAIT_TIMEOUT)
                .until(ExpectedConditions.elementToBeClickable(By.id("finish")))
                .click();
    }

    @When("{actor} sorts the products by {sortOrder}")
    public void actorSortsProductsBy(String actor, SortOrder sortOrder) {
        WebDriver driver = BrowserSession.getOrCreate();
        WebElement dropdown = new WebDriverWait(driver, WAIT_TIMEOUT)
                .until(ExpectedConditions.visibilityOfElementLocated(
                        By.cssSelector("[data-test='product-sort-container'], .product_sort_container")));
        new Select(dropdown).selectByValue(sortOrder.optionValue());
    }

    @Then("{actor} should see an accurate order summary total")
    public void actorShouldSeeAccurateOrderSummaryTotal(String actor) {
        WebDriver driver = BrowserSession.getOrCreate();
        WebDriverWait wait = new WebDriverWait(driver, WAIT_TIMEOUT);
        String subtotalText = wait.until(ExpectedConditions.visibilityOfElementLocated(
                By.cssSelector(".summary_subtotal_label"))).getText();
        String taxText = driver.findElement(By.cssSelector(".summary_tax_label")).getText();
        String totalText = driver.findElement(By.cssSelector(".summary_total_label")).getText();

        OrderSummary summary = new OrderSummary(
                OrderSummary.parseAmount(subtotalText),
                OrderSummary.parseAmount(taxText),
                OrderSummary.parseAmount(totalText)
        );
        assertEquals(0, summary.expectedTotal().compareTo(summary.total()),
                "Expected order total " + summary.expectedTotal() + " but got " + summary.total());
    }

    @Then("{actor} should see products ordered by {sortOrder}")
    public void actorShouldSeeProductsOrderedBy(String actor, SortOrder sortOrder) {
        WebDriver driver = BrowserSession.getOrCreate();
        if (sortOrder == SortOrder.NAME_ASC || sortOrder == SortOrder.NAME_DESC) {
            List<String> actual = driver.findElements(By.cssSelector(".inventory_item_name"))
                    .stream().map(e -> e.getText().trim()).toList();
            assertFalse(actual.isEmpty(), "Expected at least one product name in catalog");
            List<String> expected = new ArrayList<>(actual);
            expected.sort(sortOrder == SortOrder.NAME_ASC
                    ? Comparator.comparing(s -> s.toLowerCase(Locale.ROOT))
                    : Comparator.comparing((String s) -> s.toLowerCase(Locale.ROOT)).reversed());
            assertEquals(expected, actual, "Product names were not sorted by " + sortOrder.label());
            return;
        }
        List<BigDecimal> actualPrices = driver.findElements(By.cssSelector(".inventory_item_price"))
                .stream().map(e -> OrderSummary.parseAmount(e.getText())).toList();
        assertFalse(actualPrices.isEmpty(), "Expected at least one product price in catalog");
        List<BigDecimal> expectedPrices = new ArrayList<>(actualPrices);
        expectedPrices.sort(sortOrder == SortOrder.PRICE_LOW_TO_HIGH
                ? Comparator.naturalOrder()
                : Comparator.reverseOrder());
        assertEquals(expectedPrices, actualPrices, "Product prices were not sorted by " + sortOrder.label());
    }

    @Then("{actor} should see the checkout error {string}")
    public void actorShouldSeeCheckoutError(String actor, String expectedMessage) {
        WebDriver driver = BrowserSession.getOrCreate();
        WebElement banner = new WebDriverWait(driver, WAIT_TIMEOUT)
                .until(ExpectedConditions.visibilityOfElementLocated(By.cssSelector("[data-test='error']")));
        assertTrue(banner.getText().contains(expectedMessage),
                "Expected checkout error containing '" + expectedMessage + "' but saw: " + banner.getText());
    }

    @Then("{actor} should see the order confirmation {string}")
    public void actorShouldSeeOrderConfirmation(String actor, String expectedMessage) {
        WebDriver driver = BrowserSession.getOrCreate();
        WebElement header = new WebDriverWait(driver, WAIT_TIMEOUT)
                .until(ExpectedConditions.visibilityOfElementLocated(By.cssSelector(".complete-header")));
        assertTrue(header.getText().contains(expectedMessage),
                "Expected confirmation containing '" + expectedMessage + "' but saw: " + header.getText());
    }
}
