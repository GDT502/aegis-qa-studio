package automation.healing;

import net.serenitybdd.screenplay.targets.Target;
import org.openqa.selenium.By;

public final class SelfHealingTarget {

    private SelfHealingTarget() {
    }

    public static Target the(String description, By primary, By... fallbacks) {
        return Target.the(description)
                .located(SelfHealingBy.forTarget(description, primary, fallbacks));
    }
}
