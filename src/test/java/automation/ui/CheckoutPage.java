package automation.ui;

import automation.healing.SelfHealingTarget;
import net.serenitybdd.screenplay.targets.Target;
import org.openqa.selenium.By;

public final class CheckoutPage {

    private CheckoutPage() {
    }

    public static final Target FIRST_NAME_FIELD = SelfHealingTarget.the(
            "first name field",
            By.cssSelector("[data-test='firstName']"),
            By.id("first-name"),
            By.name("firstName")
    );

    public static final Target LAST_NAME_FIELD = SelfHealingTarget.the(
            "last name field",
            By.cssSelector("[data-test='lastName']"),
            By.id("last-name"),
            By.name("lastName")
    );

    public static final Target POSTAL_CODE_FIELD = SelfHealingTarget.the(
            "postal code field",
            By.cssSelector("[data-test='postalCode']"),
            By.id("postal-code"),
            By.name("postalCode")
    );

    public static final Target CONTINUE_BUTTON = SelfHealingTarget.the(
            "continue checkout button",
            By.cssSelector("[data-test='continue']"),
            By.id("continue"),
            By.name("continue")
    );

    public static final Target CANCEL_BUTTON = SelfHealingTarget.the(
            "cancel checkout button",
            By.cssSelector("[data-test='cancel']"),
            By.id("cancel"),
            By.name("cancel")
    );

    public static final Target ERROR_BANNER = Target.the("checkout validation error banner")
            .locatedBy("[data-test='error']");

    public static final Target SUMMARY_ITEM_NAMES = Target.the("items in checkout overview")
            .locatedBy("[data-test='inventory-item-name']");

    public static final Target SUBTOTAL_LABEL = Target.the("checkout subtotal label")
            .locatedBy("[data-test='subtotal-label']");

    public static final Target TAX_LABEL = Target.the("checkout tax label")
            .locatedBy("[data-test='tax-label']");

    public static final Target TOTAL_LABEL = Target.the("checkout total label")
            .locatedBy("[data-test='total-label']");

    public static final Target FINISH_BUTTON = SelfHealingTarget.the(
            "finish order button",
            By.cssSelector("[data-test='finish']"),
            By.id("finish"),
            By.name("finish")
    );

    public static final Target CONFIRMATION_HEADER = Target.the("order confirmation header")
            .locatedBy("[data-test='complete-header']");
}
