package automation.ui;

import automation.healing.SelfHealingTarget;
import net.serenitybdd.screenplay.targets.Target;
import org.openqa.selenium.By;

public final class ProductDetailPage {

    private ProductDetailPage() {
    }

    public static final Target PRODUCT_NAME = Target.the("product detail title")
            .locatedBy("[data-test='inventory-item-name']");

    public static final Target PRODUCT_DESCRIPTION = Target.the("product detail description")
            .locatedBy("[data-test='inventory-item-desc']");

    public static final Target PRODUCT_PRICE = Target.the("product detail price")
            .locatedBy("[data-test='inventory-item-price']");

    public static final Target ADD_TO_CART_BUTTON = SelfHealingTarget.the(
            "detail add to cart button",
            By.cssSelector("[data-test='add-to-cart']"),
            By.id("add-to-cart"),
            By.name("add-to-cart")
    );

    public static final Target REMOVE_BUTTON = SelfHealingTarget.the(
            "detail remove button",
            By.cssSelector("[data-test='remove']"),
            By.id("remove"),
            By.name("remove")
    );

    public static final Target BACK_TO_PRODUCTS_BUTTON = SelfHealingTarget.the(
            "back to products button",
            By.cssSelector("[data-test='back-to-products']"),
            By.id("back-to-products"),
            By.name("back-to-products")
    );

    public static final Target REVIEWS_SECTION = Target.the("customer reviews section")
            .locatedBy("[data-test='product-reviews']");
}
