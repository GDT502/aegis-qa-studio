package automation.ui;

import automation.healing.SelfHealingTarget;
import net.serenitybdd.screenplay.targets.Target;
import org.openqa.selenium.By;

public final class CartPage {

    private static final String CART_ITEM_XPATH =
            "//div[@data-test='inventory-item'][.//div[@data-test='inventory-item-name' and normalize-space()='{0}']]";

    private CartPage() {
    }

    public static final Target CART_ITEM_NAMES = Target.the("items listed in the shopping cart")
            .locatedBy("[data-test='inventory-item-name']");

    public static final Target REMOVE_BUTTON_FOR = Target.the("remove cart item button for '{0}'")
            .locatedBy(CART_ITEM_XPATH + "//button[starts-with(@data-test,'remove')]");

    public static final Target CONTINUE_SHOPPING_BUTTON = SelfHealingTarget.the(
            "continue shopping button",
            By.cssSelector("[data-test='continue-shopping']"),
            By.id("continue-shopping"),
            By.name("continue-shopping")
    );

    public static final Target CHECKOUT_BUTTON = SelfHealingTarget.the(
            "checkout button",
            By.cssSelector("[data-test='checkout']"),
            By.id("checkout"),
            By.name("checkout")
    );
}
