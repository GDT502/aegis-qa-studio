package automation.questions;

import automation.ui.HeaderBar;
import net.serenitybdd.screenplay.Question;
import net.serenitybdd.screenplay.questions.Presence;
import net.serenitybdd.screenplay.questions.Text;

public final class CartBadge {

    private CartBadge() {
    }

    public static Question<Integer> itemCount() {
        return Question.about("the shopping cart badge item count").answeredBy(actor -> {
            if (Boolean.TRUE.equals(Presence.of(HeaderBar.CART_BADGE).answeredBy(actor))) {
                return Text.of(HeaderBar.CART_BADGE).asInteger().answeredBy(actor);
            }
            return 0;
        });
    }
}
