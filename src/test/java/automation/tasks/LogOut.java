package automation.tasks;

import automation.ui.HeaderBar;
import automation.ui.LoginForm;
import net.serenitybdd.screenplay.Performable;
import net.serenitybdd.screenplay.Task;
import net.serenitybdd.screenplay.actions.Click;
import net.serenitybdd.screenplay.waits.WaitUntil;

import static net.serenitybdd.screenplay.matchers.WebElementStateMatchers.isClickable;
import static net.serenitybdd.screenplay.matchers.WebElementStateMatchers.isVisible;

public final class LogOut {

    private LogOut() {
    }

    public static Performable now() {
        return Task.where(
                "{0} logs out of the store",
                Click.on(HeaderBar.MENU_BUTTON),
                WaitUntil.the(HeaderBar.LOGOUT_LINK, isClickable()),
                Click.on(HeaderBar.LOGOUT_LINK),
                WaitUntil.the(LoginForm.LOGIN_BUTTON, isVisible())
        );
    }
}
