package automation.ui;

import net.serenitybdd.screenplay.targets.Target;

public final class HeaderBar {

    private HeaderBar() {
    }

    public static final Target MENU_BUTTON = Target.the("navigation menu button")
            .locatedBy("#react-burger-menu-btn");

    public static final Target LOGOUT_LINK = Target.the("logout link")
            .locatedBy("[data-test='logout-sidebar-link']");

    public static final Target CART_LINK = Target.the("shopping cart link")
            .locatedBy("[data-test='shopping-cart-link']");

    public static final Target CART_BADGE = Target.the("shopping cart badge")
            .locatedBy("[data-test='shopping-cart-badge']");
}
