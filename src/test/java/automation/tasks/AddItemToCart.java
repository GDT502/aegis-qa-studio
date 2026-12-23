package automation.tasks;

import automation.ui.InventoryPage;
import net.serenitybdd.screenplay.Performable;
import net.serenitybdd.screenplay.Task;
import net.serenitybdd.screenplay.actions.Click;
import net.serenitybdd.screenplay.waits.WaitUntil;

import static net.serenitybdd.screenplay.matchers.WebElementStateMatchers.isClickable;

public final class AddItemToCart {

    private AddItemToCart() {
    }

    public static Performable named(String productName) {
        return Task.where(
                "{0} adds '" + productName + "' to the shopping cart",
                WaitUntil.the(InventoryPage.ADD_TO_CART_BUTTON_FOR.of(productName), isClickable()),
                Click.on(InventoryPage.ADD_TO_CART_BUTTON_FOR.of(productName))
        );
    }
}
