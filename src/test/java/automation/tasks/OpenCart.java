package automation.tasks;

import automation.ui.CartPage;
import automation.ui.HeaderBar;
import net.serenitybdd.screenplay.Performable;
import net.serenitybdd.screenplay.Task;
import net.serenitybdd.screenplay.actions.Click;
import net.serenitybdd.screenplay.waits.WaitUntil;

import static net.serenitybdd.screenplay.matchers.WebElementStateMatchers.isVisible;

public final class OpenCart {

    private OpenCart() {
    }

    public static Performable now() {
        return Task.where(
                "{0} opens the shopping cart",
                Click.on(HeaderBar.CART_LINK),
                WaitUntil.the(CartPage.CHECKOUT_BUTTON, isVisible())
        );
    }
}
