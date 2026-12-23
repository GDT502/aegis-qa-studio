package automation.tasks;

import automation.model.SortOrder;
import automation.ui.InventoryPage;
import net.serenitybdd.screenplay.Performable;
import net.serenitybdd.screenplay.Task;
import net.serenitybdd.screenplay.actions.SelectFromOptions;

public final class SortProducts {

    private SortProducts() {
    }

    public static Performable by(SortOrder sortOrder) {
        return Task.where(
                "{0} sorts products by '" + sortOrder.label() + "'",
                SelectFromOptions.byValue(sortOrder.optionValue()).from(InventoryPage.SORT_DROPDOWN)
        );
    }
}
