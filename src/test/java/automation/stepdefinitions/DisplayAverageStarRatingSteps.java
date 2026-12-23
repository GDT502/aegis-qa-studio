package automation.stepdefinitions;

import automation.support.FeatureAvailability;
import io.cucumber.java.en.Given;
import io.cucumber.java.en.Then;

public class DisplayAverageStarRatingSteps {

    @Given("an unauthenticated visitor opens the protected feature URL directly")
    public void givenAnUnauthenticatedVisitorOpensTheProtected() {
        FeatureAvailability.requireNotYetBuilt(
                "an unauthenticated visitor opens the protected feature URL d",
                "Implement Screenplay action/assertion for this generated step"
        );
    }

    @Then("access should be denied and redirected to the login page")
    public void thenAccessShouldBeDeniedAndRedirected() {
        FeatureAvailability.requireNotYetBuilt(
                "access should be denied and redirected to the login page",
                "Implement Screenplay action/assertion for this generated step"
        );
    }
}
