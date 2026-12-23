package automation.stepdefinitions;

import automation.model.Customer;
import automation.model.SortOrder;
import automation.model.UserAccount;
import io.cucumber.java.After;
import io.cucumber.java.Before;
import io.cucumber.java.DataTableType;
import io.cucumber.java.ParameterType;
import net.serenitybdd.screenplay.Actor;
import net.serenitybdd.screenplay.actors.OnStage;
import net.serenitybdd.screenplay.actors.OnlineCast;

import java.util.Locale;
import java.util.Map;

public class ParameterDefinitions {

    @ParameterType("he|she|they|He|She|They|[A-Z][a-z]+")
    public Actor actor(String actorName) {
        String normalized = actorName.toLowerCase(Locale.ROOT);
        if ("he".equals(normalized) || "she".equals(normalized) || "they".equals(normalized)) {
            return OnStage.theActorInTheSpotlight();
        }
        return OnStage.theActorCalled(actorName);
    }

    @ParameterType("\"([^\"]+)\"")
    public UserAccount account(String accountDescription) {
        return UserAccount.fromDescription(accountDescription);
    }

    @ParameterType("\"([^\"]+)\"")
    public SortOrder sortOrder(String sortOrderDescription) {
        return SortOrder.fromDescription(sortOrderDescription);
    }

    @DataTableType
    public Customer customerEntry(Map<String, String> row) {
        String firstName = row.getOrDefault("firstName", row.getOrDefault("first name", ""));
        String lastName = row.getOrDefault("lastName", row.getOrDefault("last name", ""));
        String postalCode = row.getOrDefault("postalCode", row.getOrDefault("postal code", ""));
        return new Customer(firstName, lastName, postalCode);
    }

    @Before
    public void setTheStage() {
        OnStage.setTheStage(new OnlineCast());
    }

    @After
    public void drawTheCurtain() {
        OnStage.drawTheCurtain();
    }
}
