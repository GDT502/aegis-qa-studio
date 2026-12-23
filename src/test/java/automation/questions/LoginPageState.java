package automation.questions;

import automation.ui.LoginForm;
import net.serenitybdd.screenplay.Question;
import net.serenitybdd.screenplay.questions.Attribute;
import net.serenitybdd.screenplay.questions.Visibility;

public final class LoginPageState {

    private LoginPageState() {
    }

    public static Question<Boolean> isDisplayed() {
        return Visibility.of(LoginForm.LOGIN_BUTTON);
    }

    public static Question<String> passwordInputType() {
        return Attribute.of(LoginForm.PASSWORD_FIELD).named("type");
    }
}
