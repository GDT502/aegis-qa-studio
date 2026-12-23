package automation.stepdefinitions;

import automation.model.UserAccount;
import automation.navigation.NavigateTo;
import automation.questions.InventoryCatalog;
import automation.questions.LoginErrorMessage;
import automation.questions.LoginPageState;
import automation.tasks.Authenticate;
import automation.tasks.LogOut;
import io.cucumber.java.en.Given;
import io.cucumber.java.en.Then;
import io.cucumber.java.en.When;
import net.serenitybdd.screenplay.Actor;
import net.serenitybdd.screenplay.ensure.Ensure;

public class AuthenticationSteps {

    @Given("{actor} is on the SauceDemo login page")
    public void actorIsOnTheSauceDemoLoginPage(Actor actor) {
        actor.wasAbleTo(NavigateTo.theSauceDemoLoginPage());
    }

    @Given("{actor} is logged in as {account}")
    public void actorIsLoggedInAs(Actor actor, UserAccount account) {
        actor.wasAbleTo(
                NavigateTo.theSauceDemoLoginPage(),
                Authenticate.as(account)
        );
    }

    @When("{actor} logs in as {account}")
    public void actorLogsInAs(Actor actor, UserAccount account) {
        actor.attemptsTo(
                Authenticate.as(account)
        );
    }

    @When("{actor} attempts to log in with username {string} and password {string}")
    public void actorAttemptsToLogInWithCredentials(Actor actor, String username, String password) {
        actor.attemptsTo(
                Authenticate.withCredentials(username, password)
        );
    }

    @When("{actor} logs out")
    public void actorLogsOut(Actor actor) {
        actor.attemptsTo(
                LogOut.now()
        );
    }

    @Then("{actor} should see the product catalog")
    public void actorShouldSeeTheProductCatalog(Actor actor) {
        actor.attemptsTo(
                Ensure.that(InventoryCatalog.pageTitle()).isEqualTo("Products"),
                Ensure.that(InventoryCatalog.displayedProductNames()).isNotEmpty()
        );
    }

    @Then("{actor} should see the login error {string}")
    public void actorShouldSeeTheLoginError(Actor actor, String expectedError) {
        actor.attemptsTo(
                Ensure.that(LoginErrorMessage.displayed()).contains(expectedError)
        );
    }

    @Then("{actor} should be returned to the login page")
    public void actorShouldBeReturnedToTheLoginPage(Actor actor) {
        actor.attemptsTo(
                Ensure.that(LoginPageState.isDisplayed()).isTrue()
        );
    }

    @Then("{actor} should see the password input is masked")
    public void actorShouldSeeThePasswordInputIsMasked(Actor actor) {
        actor.attemptsTo(
                Ensure.that(LoginPageState.passwordInputType()).isEqualTo("password")
        );
    }
}
