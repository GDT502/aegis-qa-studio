package automation.questions;

import automation.model.OrderSummary;
import automation.ui.InventoryPage;
import net.serenitybdd.screenplay.Question;
import net.serenitybdd.screenplay.questions.Text;

import java.math.BigDecimal;
import java.util.Collection;
import java.util.List;

public final class InventoryCatalog {

    private InventoryCatalog() {
    }

    public static Question<String> pageTitle() {
        return Text.of(InventoryPage.PAGE_TITLE).asString();
    }

    public static Question<Collection<String>> displayedProductNames() {
        return Text.ofEach(InventoryPage.PRODUCT_NAMES);
    }

    public static Question<List<BigDecimal>> displayedProductPrices() {
        return Question.about("the displayed product prices").answeredBy(actor ->
                Text.ofEach(InventoryPage.PRODUCT_PRICES).answeredBy(actor).stream()
                        .map(OrderSummary::parseAmount)
                        .toList()
        );
    }
}
