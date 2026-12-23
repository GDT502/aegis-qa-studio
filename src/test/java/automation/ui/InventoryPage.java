package automation.ui;

import net.serenitybdd.screenplay.targets.Target;

public final class InventoryPage {

    private static final String PRODUCT_CARD_XPATH =
            "//div[@data-test='inventory-item'][.//div[@data-test='inventory-item-name' and normalize-space()='{0}']]";

    private InventoryPage() {
    }

    public static final Target PAGE_TITLE = Target.the("inventory page title")
            .locatedBy("[data-test='title']");

    public static final Target PRODUCT_NAMES = Target.the("displayed product names")
            .locatedBy("[data-test='inventory-item-name']");

    public static final Target PRODUCT_TITLE_LINK_FOR = Target.the("product link for '{0}'")
            .locatedBy("//div[@data-test='inventory-item-name' and normalize-space()='{0}']");

    public static final Target PRODUCT_PRICES = Target.the("displayed product prices")
            .locatedBy("[data-test='inventory-item-price']");

    public static final Target SORT_DROPDOWN = Target.the("product sort dropdown")
            .locatedBy("[data-test='product-sort-container']");

    public static final Target ADD_TO_CART_BUTTON_FOR = Target.the("add to cart button for '{0}'")
            .locatedBy(PRODUCT_CARD_XPATH + "//button[starts-with(@data-test,'add-to-cart')]");

    public static final Target REMOVE_FROM_CART_BUTTON_FOR = Target.the("remove button for '{0}'")
            .locatedBy(PRODUCT_CARD_XPATH + "//button[starts-with(@data-test,'remove')]");
}
