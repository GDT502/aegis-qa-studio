package automation.stepdefinitions;

import automation.healing.HealingRecorder;
import automation.healing.SelfHealingTarget;
import automation.ui.CheckoutPage;
import io.cucumber.java.en.Then;
import io.cucumber.java.en.When;
import net.serenitybdd.screenplay.Actor;
import net.serenitybdd.screenplay.actions.Click;
import net.serenitybdd.screenplay.ensure.Ensure;
import net.serenitybdd.screenplay.targets.Target;
import net.serenitybdd.screenplay.waits.WaitUntil;
import org.openqa.selenium.By;

import static net.serenitybdd.screenplay.matchers.WebElementStateMatchers.isVisible;

public class SelfHealingSteps {

    private static final Target STALE_CHECKOUT_WITH_FALLBACK = SelfHealingTarget.the(
            "checkout button",
            By.cssSelector("[data-test='legacy-checkout-btn']"),
            By.id("checkout")
    );

    private static final Target STALE_FINISH_WITHOUT_FALLBACK = SelfHealingTarget.the(
            "finish order button",
            By.cssSelector("[data-test='renamed-finish-order-btn']")
    );

    @When("{actor} proceeds to checkout using a stale locator with fallback")
    public void actorProceedsToCheckoutUsingStaleLocatorWithFallback(Actor actor) {
        actor.attemptsTo(
                Click.on(STALE_CHECKOUT_WITH_FALLBACK),
                WaitUntil.the(CheckoutPage.FIRST_NAME_FIELD, isVisible())
        );
    }

    @When("{actor} confirms the order using a completely broken locator")
    public void actorConfirmsOrderUsingBrokenLocator(Actor actor) {
        actor.attemptsTo(
                Click.on(STALE_FINISH_WITHOUT_FALLBACK),
                WaitUntil.the(CheckoutPage.CONFIRMATION_HEADER, isVisible())
        );
    }

    @Then("{actor} should see a self-healing event recorded for {string}")
    public void actorShouldSeeSelfHealingEventRecordedFor(Actor actor, String targetName) {
        boolean recorded = HealingRecorder.events().stream()
                .anyMatch(event -> targetName.equalsIgnoreCase(event.targetName()));
        actor.attemptsTo(
                Ensure.that(recorded).isTrue()
        );
    }
}
