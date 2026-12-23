package automation.tasks;

import automation.ui.CheckoutPage;
import net.serenitybdd.screenplay.Performable;
import net.serenitybdd.screenplay.Task;
import net.serenitybdd.screenplay.actions.Click;

public final class CancelCheckout {

    private CancelCheckout() {
    }

    public static Performable now() {
        return Task.where(
                "{0} cancels checkout",
                Click.on(CheckoutPage.CANCEL_BUTTON)
        );
    }
}
