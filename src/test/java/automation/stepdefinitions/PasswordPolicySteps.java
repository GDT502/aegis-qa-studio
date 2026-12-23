package automation.stepdefinitions;

import automation.support.FeatureAvailability;
import io.cucumber.java.en.Given;
import io.cucumber.java.en.Then;
import io.cucumber.java.en.When;
import net.serenitybdd.screenplay.Actor;
import net.serenitybdd.screenplay.abilities.BrowseTheWeb;
import net.serenitybdd.screenplay.ensure.Ensure;

public class PasswordPolicySteps {

    private static final String REGISTRATION_FEATURE = "Registration / Password Update Form";

    @Then("{actor} should be on an HTTPS page")
    public void actorShouldBeOnAnHttpsPage(Actor actor) {
        String currentUrl = BrowseTheWeb.as(actor).getDriver().getCurrentUrl();
        actor.attemptsTo(
                Ensure.that(currentUrl).startsWith("https://")
        );
    }

    @Given("{actor} is on the registration or password update form")
    public void actorIsOnRegistrationOrPasswordForm(Actor actor) {
        FeatureAvailability.requireNotYetBuilt(
                REGISTRATION_FEATURE,
                "SauceDemo only exposes a static login page; registration/password-update form is not yet built"
        );
    }

    @When("{actor} enters candidate password {string} and submits the password form")
    public void actorEntersCandidatePasswordAndSubmits(Actor actor, String candidatePassword) {
        FeatureAvailability.requireNotYetBuilt(
                REGISTRATION_FEATURE,
                "Wire to registration form locators once UI is deployed"
        );
    }

    @When("{actor} enters candidate password {string} and confirm password {string}")
    public void actorEntersPasswordAndConfirmPassword(
            Actor actor,
            String candidatePassword,
            String confirmPassword) {
        FeatureAvailability.requireNotYetBuilt(
                REGISTRATION_FEATURE,
                "Wire to Confirm Password field once UI is deployed"
        );
    }

    @When("{actor} toggles password visibility on and off")
    public void actorTogglesPasswordVisibility(Actor actor) {
        FeatureAvailability.requireNotYetBuilt(
                "Password Visibility Toggle",
                "Show/hide toggle control is not yet built on SauceDemo"
        );
    }

    @Then("the password form should reject submission with {string}")
    public void passwordFormShouldRejectWith(String expectedError) {
        FeatureAvailability.requireNotYetBuilt(
                REGISTRATION_FEATURE,
                "Assert validation error banner contains: " + expectedError
        );
    }

    @Then("the password update should succeed")
    public void passwordUpdateShouldSucceed() {
        FeatureAvailability.requireNotYetBuilt(
                REGISTRATION_FEATURE,
                "Assert password confirmation banner once registration/update UI is deployed"
        );
    }

    @Then("the password field should switch between visible text and masked input")
    public void passwordFieldShouldSwitchMasking() {
        FeatureAvailability.requireNotYetBuilt(
                "Password Visibility Toggle",
                "Assert input type toggles between 'text' and 'password'"
        );
    }
}
