package automation.tasks;

import automation.model.Customer;
import net.serenitybdd.screenplay.Performable;
import net.serenitybdd.screenplay.Task;

public final class CompleteCheckout {

    private CompleteCheckout() {
    }

    public static Performable forCustomer(Customer customer) {
        return Task.where(
                "{0} completes checkout for " + customer.firstName() + " " + customer.lastName(),
                ProceedToCheckout.now(),
                SubmitCustomerDetails.forCustomer(customer),
                ConfirmOrder.now()
        );
    }
}
