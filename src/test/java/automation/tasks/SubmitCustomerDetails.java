package automation.tasks;

import automation.model.Customer;
import automation.ui.CheckoutPage;
import net.serenitybdd.screenplay.Performable;
import net.serenitybdd.screenplay.Task;
import net.serenitybdd.screenplay.actions.Clear;
import net.serenitybdd.screenplay.actions.Click;
import net.serenitybdd.screenplay.actions.Enter;
import net.serenitybdd.screenplay.targets.Target;

public final class SubmitCustomerDetails {

    private SubmitCustomerDetails() {
    }

    public static Performable forCustomer(Customer customer) {
        return Task.where(
                "{0} submits checkout details for " + customer.firstName() + " " + customer.lastName(),
                enterOrClear(customer.firstName(), CheckoutPage.FIRST_NAME_FIELD),
                enterOrClear(customer.lastName(), CheckoutPage.LAST_NAME_FIELD),
                enterOrClear(customer.postalCode(), CheckoutPage.POSTAL_CODE_FIELD),
                Click.on(CheckoutPage.CONTINUE_BUTTON)
        );
    }

    private static Performable enterOrClear(String value, Target target) {
        if (value == null || value.isEmpty()) {
            return Clear.field(target);
        }
        return Enter.theValue(value).into(target);
    }
}
