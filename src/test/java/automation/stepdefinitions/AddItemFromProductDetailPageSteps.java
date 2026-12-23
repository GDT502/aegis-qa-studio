package automation.stepdefinitions;

import automation.healing.SelfHealingTarget;
import io.cucumber.java.en.Then;
import io.cucumber.java.en.When;
import net.serenitybdd.screenplay.Actor;
import net.serenitybdd.screenplay.actions.Click;
import net.serenitybdd.screenplay.ensure.Ensure;
import net.serenitybdd.screenplay.questions.Visibility;
import net.serenitybdd.screenplay.targets.Target;
import net.serenitybdd.screenplay.waits.WaitUntil;
import org.openqa.selenium.By;

import static net.serenitybdd.screenplay.matchers.WebElementStateMatchers.isVisible;

public class AddItemFromProductDetailPageSteps {

    @When("{actor} clicks the add-to-cart button")
    public void whenActorClicksTheAddToCart(Actor actor) {
        Target element = SelfHealingTarget.the(
                "detail add-to-cart button",
                By.cssSelector("[data-test='add-to-cart']")
        );
        actor.attemptsTo(
                WaitUntil.the(element, isVisible()),
                Click.on(element)
        );
    }

    @Then("{actor} should see the remove button visible")
    public void thenActorShouldSeeTheRemoveButton(Actor actor) {
        Target element = SelfHealingTarget.the(
                "detail remove button",
                By.cssSelector("[data-test='remove']")
        );
        actor.attemptsTo(
                WaitUntil.the(element, isVisible()),
                Ensure.that(Visibility.of(element)).isTrue()
        );
    }

    @When("{actor} clicks the back-to-products button")
    public void whenActorClicksTheBackToProducts(Actor actor) {
        Target element = SelfHealingTarget.the(
                "back-to-products button",
                By.cssSelector("[data-test='back-to-products']")
        );
        actor.attemptsTo(
                WaitUntil.the(element, isVisible()),
                Click.on(element)
        );
    }
}
