package automation.tasks;

import automation.ui.CartPage;
import automation.ui.InventoryPage;
import net.serenitybdd.screenplay.Performable;
import net.serenitybdd.screenplay.Task;
import net.serenitybdd.screenplay.actions.Click;
import net.serenitybdd.screenplay.waits.WaitUntil;

import static net.serenitybdd.screenplay.matchers.WebElementStateMatchers.isClickable;

public final class RemoveItemFromCart {

    private RemoveItemFromCart() {
    }

    public static Performable fromInventory(String productName) {
        return Task.where(
                "{0} removes '" + productName + "' from the product catalog",
                WaitUntil.the(InventoryPage.REMOVE_FROM_CART_BUTTON_FOR.of(productName), isClickable()),
                Click.on(InventoryPage.REMOVE_FROM_CART_BUTTON_FOR.of(productName))
        );
    }

    public static Performable fromCartPage(String productName) {
        return Task.where(
                "{0} removes '" + productName + "' from the shopping cart",
                WaitUntil.the(CartPage.REMOVE_BUTTON_FOR.of(productName), isClickable()),
                Click.on(CartPage.REMOVE_BUTTON_FOR.of(productName))
        );
    }
}
