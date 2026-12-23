package automation.questions;

import automation.ui.CheckoutPage;
import net.serenitybdd.screenplay.Question;
import net.serenitybdd.screenplay.questions.Text;

public final class CheckoutConfirmation {

    private CheckoutConfirmation() {
    }

    public static Question<String> header() {
        return Text.of(CheckoutPage.CONFIRMATION_HEADER).asString();
    }
}
