package automation.questions;

import automation.model.OrderSummary;
import automation.ui.CheckoutPage;
import net.serenitybdd.screenplay.Question;
import net.serenitybdd.screenplay.questions.Text;

import java.math.BigDecimal;
import java.util.Collection;

public final class CheckoutOverview {

    private CheckoutOverview() {
    }

    public static Question<Collection<String>> itemNames() {
        return Text.ofEach(CheckoutPage.SUMMARY_ITEM_NAMES);
    }

    public static Question<OrderSummary> summary() {
        return Question.about("the checkout order summary").answeredBy(actor -> {
            BigDecimal subtotal = OrderSummary.parseAmount(Text.of(CheckoutPage.SUBTOTAL_LABEL).answeredBy(actor));
            BigDecimal tax = OrderSummary.parseAmount(Text.of(CheckoutPage.TAX_LABEL).answeredBy(actor));
            BigDecimal total = OrderSummary.parseAmount(Text.of(CheckoutPage.TOTAL_LABEL).answeredBy(actor));
            return new OrderSummary(subtotal, tax, total);
        });
    }

    public static Question<String> errorMessage() {
        return Text.of(CheckoutPage.ERROR_BANNER).asString();
    }
}
