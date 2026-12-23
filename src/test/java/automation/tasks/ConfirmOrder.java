package automation.tasks;

import automation.ui.CheckoutPage;
import net.serenitybdd.screenplay.Performable;
import net.serenitybdd.screenplay.Task;
import net.serenitybdd.screenplay.actions.Click;
import net.serenitybdd.screenplay.waits.WaitUntil;

import static net.serenitybdd.screenplay.matchers.WebElementStateMatchers.isClickable;
import static net.serenitybdd.screenplay.matchers.WebElementStateMatchers.isVisible;

public final class ConfirmOrder {

    private ConfirmOrder() {
    }

    public static Performable now() {
        return Task.where(
                "{0} confirms the order",
                WaitUntil.the(CheckoutPage.FINISH_BUTTON, isClickable()),
                Click.on(CheckoutPage.FINISH_BUTTON),
                WaitUntil.the(CheckoutPage.CONFIRMATION_HEADER, isVisible())
        );
    }
}
