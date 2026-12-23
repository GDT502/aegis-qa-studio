package automation.tasks;

import automation.ui.CartPage;
import automation.ui.CheckoutPage;
import net.serenitybdd.screenplay.Performable;
import net.serenitybdd.screenplay.Task;
import net.serenitybdd.screenplay.actions.Click;
import net.serenitybdd.screenplay.waits.WaitUntil;

import static net.serenitybdd.screenplay.matchers.WebElementStateMatchers.isVisible;

public final class ProceedToCheckout {

    private ProceedToCheckout() {
    }

    public static Performable now() {
        return Task.where(
                "{0} proceeds to checkout",
                Click.on(CartPage.CHECKOUT_BUTTON),
                WaitUntil.the(CheckoutPage.FIRST_NAME_FIELD, isVisible())
        );
    }
}
