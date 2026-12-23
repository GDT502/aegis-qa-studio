package automation.navigation;

import automation.ui.LoginForm;
import net.serenitybdd.screenplay.Performable;
import net.serenitybdd.screenplay.Task;
import net.serenitybdd.screenplay.actions.Open;
import net.serenitybdd.screenplay.waits.WaitUntil;

import static net.serenitybdd.screenplay.matchers.WebElementStateMatchers.isVisible;

public final class NavigateTo {

    private NavigateTo() {
    }

    public static Performable theSauceDemoLoginPage() {
        return Task.where(
                "{0} opens the SauceDemo login page",
                Open.browserOn().thePageNamed("webdriver.base.url"),
                WaitUntil.the(LoginForm.USERNAME_FIELD, isVisible())
        );
    }
}
