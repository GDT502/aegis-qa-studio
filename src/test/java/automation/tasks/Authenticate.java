package automation.tasks;

import automation.interactions.EnterSecret;
import automation.model.UserAccount;
import automation.ui.LoginForm;
import net.serenitybdd.screenplay.Performable;
import net.serenitybdd.screenplay.Task;
import net.serenitybdd.screenplay.actions.Clear;
import net.serenitybdd.screenplay.actions.Click;
import net.serenitybdd.screenplay.actions.Enter;

public final class Authenticate {

    private Authenticate() {
    }

    public static Performable as(UserAccount account) {
        return withCredentials(account.username(), account.password());
    }

    public static Performable withCredentials(String username, String password) {
        String safeUsername = username == null ? "" : username;
        Performable enterUsername = safeUsername.isEmpty()
                ? Clear.field(LoginForm.USERNAME_FIELD)
                : Enter.theValue(safeUsername).into(LoginForm.USERNAME_FIELD);

        return Task.where(
                "{0} logs in with username '" + safeUsername + "'",
                enterUsername,
                EnterSecret.into(LoginForm.PASSWORD_FIELD, password),
                Click.on(LoginForm.LOGIN_BUTTON)
        );
    }
}
