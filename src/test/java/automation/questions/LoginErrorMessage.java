package automation.questions;

import automation.ui.LoginForm;
import net.serenitybdd.screenplay.Question;
import net.serenitybdd.screenplay.questions.Text;

public final class LoginErrorMessage {

    private LoginErrorMessage() {
    }

    public static Question<String> displayed() {
        return Text.of(LoginForm.ERROR_BANNER).asString();
    }
}
