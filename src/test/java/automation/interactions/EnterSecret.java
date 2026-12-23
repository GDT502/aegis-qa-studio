package automation.interactions;

import net.serenitybdd.core.pages.WebElementFacade;
import net.serenitybdd.screenplay.Performable;
import net.serenitybdd.screenplay.Task;
import net.serenitybdd.screenplay.targets.Target;

public final class EnterSecret {

    private EnterSecret() {
    }

    public static Performable into(Target target, String secret) {
        return Task.where(
                "{0} enters a secret value into " + target.getName(),
                actor -> {
                    WebElementFacade element = target.resolveFor(actor);
                    element.clear();
                    if (secret != null && !secret.isEmpty()) {
                        element.sendKeys(secret);
                    }
                }
        );
    }
}
