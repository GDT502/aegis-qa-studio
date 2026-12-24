package automation.stepdefinitions;

import automation.browser.BrowserSession;
import automation.model.Customer;
import automation.model.SortOrder;
import automation.model.UserAccount;
import io.cucumber.java.After;
import io.cucumber.java.DataTableType;
import io.cucumber.java.ParameterType;

import java.util.Map;

public class ParameterDefinitions {

    @ParameterType("he|she|they|He|She|They|[A-Z][a-z]+")
    public String actor(String actorName) {
        return actorName;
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

    @After
    public void closeBrowserSession() {
        BrowserSession.close();
    }
}
