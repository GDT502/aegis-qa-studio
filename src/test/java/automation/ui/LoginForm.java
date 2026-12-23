package automation.ui;

import automation.healing.SelfHealingTarget;
import net.serenitybdd.screenplay.targets.Target;
import org.openqa.selenium.By;

public final class LoginForm {

    private LoginForm() {
    }

    public static final Target USERNAME_FIELD = SelfHealingTarget.the(
            "username field",
            By.cssSelector("[data-test='username']"),
            By.id("user-name"),
            By.name("user-name")
    );

    public static final Target PASSWORD_FIELD = SelfHealingTarget.the(
            "password field",
            By.cssSelector("[data-test='password']"),
            By.id("password"),
            By.name("password")
    );

    public static final Target LOGIN_BUTTON = SelfHealingTarget.the(
            "login button",
            By.cssSelector("[data-test='login-button']"),
            By.id("login-button"),
            By.name("login-button")
    );

    public static final Target ERROR_BANNER = Target.the("login error banner")
            .locatedBy("[data-test='error']");
}
