package automation.questions;

import automation.ui.CartPage;
import net.serenitybdd.screenplay.Question;
import net.serenitybdd.screenplay.questions.Text;

import java.util.Collection;

public final class ShoppingCart {

    private ShoppingCart() {
    }

    public static Question<Collection<String>> itemNames() {
        return Text.ofEach(CartPage.CART_ITEM_NAMES);
    }
}
