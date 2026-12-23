package automation.stepdefinitions;

import io.cucumber.java.en.Given;
import io.cucumber.java.en.Then;
import io.cucumber.java.en.When;
import net.serenitybdd.screenplay.Actor;
import net.serenitybdd.screenplay.abilities.BrowseTheWeb;
import net.serenitybdd.screenplay.actions.Click;
import net.serenitybdd.screenplay.actions.Enter;
import net.serenitybdd.screenplay.actions.Open;
import net.serenitybdd.screenplay.actions.SelectFromOptions;
import net.serenitybdd.screenplay.ensure.Ensure;
import net.serenitybdd.screenplay.targets.Target;
import net.serenitybdd.screenplay.waits.WaitUntil;
import org.openqa.selenium.By;

import static net.serenitybdd.screenplay.matchers.WebElementStateMatchers.isClickable;
import static net.serenitybdd.screenplay.matchers.WebElementStateMatchers.isVisible;

public class RecordedJourneySteps {

    @Given("{actor} opens recorded URL {string}")
    public void actorOpensRecordedUrl(Actor actor, String url) {
        actor.attemptsTo(Open.url(url));
    }

    @When("{actor} types {string} into recorded selector {string}")
    public void actorTypesIntoRecordedSelector(Actor actor, String value, String selector) {
        Target field = Target.the("recorded field " + selector).located(By.cssSelector(selector));
        actor.attemptsTo(
                WaitUntil.the(field, isVisible()),
                Enter.theValue(value).into(field)
        );
    }

    @When("{actor} clicks recorded selector {string}")
    public void actorClicksRecordedSelector(Actor actor, String selector) {
        Target element = Target.the("recorded element " + selector).located(By.cssSelector(selector));
        actor.attemptsTo(
                WaitUntil.the(element, isClickable()),
                Click.on(element)
        );
    }

    @When("{actor} selects {string} in recorded selector {string}")
    public void actorSelectsInRecordedSelector(Actor actor, String value, String selector) {
        Target dropdown = Target.the("recorded dropdown " + selector).located(By.cssSelector(selector));
        actor.attemptsTo(
                WaitUntil.the(dropdown, isVisible()),
                SelectFromOptions.byValue(value).from(dropdown)
        );
    }

    @Then("the recorded browser URL should contain {string}")
    public void recordedBrowserUrlShouldContain(String expectedFragment) {
        String currentUrl = BrowseTheWeb.as(
                net.serenitybdd.screenplay.actors.OnStage.theActorInTheSpotlight()
        ).getDriver().getCurrentUrl();
        net.serenitybdd.screenplay.actors.OnStage.theActorInTheSpotlight().attemptsTo(
                Ensure.that(currentUrl).contains(expectedFragment)
        );
    }
}
