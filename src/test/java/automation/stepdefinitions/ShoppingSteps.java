package automation.stepdefinitions;

import automation.model.Customer;
import automation.model.OrderSummary;
import automation.model.SortOrder;
import automation.questions.CartBadge;
import automation.questions.CheckoutConfirmation;
import automation.questions.CheckoutOverview;
import automation.questions.InventoryCatalog;
import automation.questions.ShoppingCart;
import automation.tasks.AddItemToCart;
import automation.tasks.CancelCheckout;
import automation.tasks.CompleteCheckout;
import automation.tasks.ConfirmOrder;
import automation.tasks.OpenCart;
import automation.tasks.ProceedToCheckout;
import automation.tasks.RemoveItemFromCart;
import automation.tasks.SortProducts;
import automation.tasks.SubmitCustomerDetails;
import io.cucumber.java.en.Then;
import io.cucumber.java.en.When;
import net.serenitybdd.screenplay.Actor;
import net.serenitybdd.screenplay.ensure.Ensure;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;

public class ShoppingSteps {

    @When("{actor} adds {string} to the shopping cart")
    public void actorAddsItemToTheShoppingCart(Actor actor, String productName) {
        actor.attemptsTo(
                AddItemToCart.named(productName)
        );
    }

    @When("{actor} adds the following products to the shopping cart:")
    public void actorAddsFollowingProductsToTheShoppingCart(Actor actor, List<String> productNames) {
        for (String productName : productNames) {
            actor.attemptsTo(AddItemToCart.named(productName));
        }
    }

    @When("{actor} removes {string} from the product catalog")
    public void actorRemovesItemFromCatalog(Actor actor, String productName) {
        actor.attemptsTo(
                RemoveItemFromCart.fromInventory(productName)
        );
    }

    @When("{actor} removes {string} from the shopping cart")
    public void actorRemovesItemFromCart(Actor actor, String productName) {
        actor.attemptsTo(
                RemoveItemFromCart.fromCartPage(productName)
        );
    }

    @When("{actor} opens the shopping cart")
    public void actorOpensTheShoppingCart(Actor actor) {
        actor.attemptsTo(
                OpenCart.now()
        );
    }

    @When("{actor} sorts the products by {sortOrder}")
    public void actorSortsProductsBy(Actor actor, SortOrder sortOrder) {
        actor.attemptsTo(
                SortProducts.by(sortOrder)
        );
    }

    @When("{actor} proceeds to checkout")
    public void actorProceedsToCheckout(Actor actor) {
        actor.attemptsTo(
                ProceedToCheckout.now()
        );
    }

    @When("{actor} submits checkout details:")
    public void actorSubmitsCheckoutDetails(Actor actor, Customer customer) {
        actor.attemptsTo(
                SubmitCustomerDetails.forCustomer(customer)
        );
    }

    @When("{actor} submits checkout details with first name {string}, last name {string}, and postal code {string}")
    public void actorSubmitsInlineCheckoutDetails(
            Actor actor,
            String firstName,
            String lastName,
            String postalCode) {
        actor.attemptsTo(
                SubmitCustomerDetails.forCustomer(new Customer(firstName, lastName, postalCode))
        );
    }

    @When("{actor} confirms the order")
    public void actorConfirmsTheOrder(Actor actor) {
        actor.attemptsTo(
                ConfirmOrder.now()
        );
    }

    @When("{actor} cancels checkout")
    public void actorCancelsCheckout(Actor actor) {
        actor.attemptsTo(
                CancelCheckout.now()
        );
    }

    @When("{actor} completes checkout with:")
    public void actorCompletesCheckoutWithTable(Actor actor, Customer customer) {
        actor.attemptsTo(
                CompleteCheckout.forCustomer(customer)
        );
    }

    @When("{actor} completes checkout with first name {string}, last name {string}, and postal code {string}")
    public void actorCompletesCheckout(Actor actor, String firstName, String lastName, String postalCode) {
        Customer customer = new Customer(firstName, lastName, postalCode);
        actor.attemptsTo(
                CompleteCheckout.forCustomer(customer)
        );
    }

    @Then("{actor} should see {int} item(s) in the cart badge")
    public void actorShouldSeeItemsInTheCartBadge(Actor actor, int expectedCount) {
        actor.attemptsTo(
                Ensure.that(CartBadge.itemCount()).isEqualTo(expectedCount)
        );
    }

    @Then("{actor} should see an empty cart badge")
    public void actorShouldSeeAnEmptyCartBadge(Actor actor) {
        actor.attemptsTo(
                Ensure.that(CartBadge.itemCount()).isEqualTo(0)
        );
    }

    @Then("{actor} should see {string} listed in the cart")
    public void actorShouldSeeProductListedInTheCart(Actor actor, String productName) {
        actor.attemptsTo(
                Ensure.that(ShoppingCart.itemNames()).contains(productName)
        );
    }

    @Then("{actor} should not see {string} listed in the cart")
    public void actorShouldNotSeeProductListedInTheCart(Actor actor, String productName) {
        actor.attemptsTo(
                Ensure.that(ShoppingCart.itemNames()).doesNotContain(productName)
        );
    }

    @Then("{actor} should see the shopping cart is empty")
    public void actorShouldSeeShoppingCartIsEmpty(Actor actor) {
        actor.attemptsTo(
                Ensure.that(ShoppingCart.itemNames()).isEmpty(),
                Ensure.that(CartBadge.itemCount()).isEqualTo(0)
        );
    }

    @Then("{actor} should see products ordered by {sortOrder}")
    public void actorShouldSeeProductsOrderedBy(Actor actor, SortOrder sortOrder) {
        switch (sortOrder) {
            case NAME_ASC -> {
                List<String> displayed = new ArrayList<>(InventoryCatalog.displayedProductNames().answeredBy(actor));
                List<String> expected = displayed.stream().sorted().toList();
                actor.attemptsTo(Ensure.that(displayed).containsExactlyElementsFrom(expected));
            }
            case NAME_DESC -> {
                List<String> displayed = new ArrayList<>(InventoryCatalog.displayedProductNames().answeredBy(actor));
                List<String> expected = displayed.stream().sorted(Comparator.reverseOrder()).toList();
                actor.attemptsTo(Ensure.that(displayed).containsExactlyElementsFrom(expected));
            }
            case PRICE_LOW_TO_HIGH -> {
                List<BigDecimal> displayed = InventoryCatalog.displayedProductPrices().answeredBy(actor);
                List<BigDecimal> expected = displayed.stream().sorted().toList();
                actor.attemptsTo(Ensure.that(displayed).containsExactlyElementsFrom(expected));
            }
            case PRICE_HIGH_TO_LOW -> {
                List<BigDecimal> displayed = InventoryCatalog.displayedProductPrices().answeredBy(actor);
                List<BigDecimal> expected = displayed.stream().sorted(Comparator.reverseOrder()).toList();
                actor.attemptsTo(Ensure.that(displayed).containsExactlyElementsFrom(expected));
            }
            default -> throw new IllegalStateException("Unexpected sort order: " + sortOrder);
        }
    }

    @Then("{actor} should see an accurate order summary total")
    public void actorShouldSeeAnAccurateOrderSummaryTotal(Actor actor) {
        OrderSummary summary = CheckoutOverview.summary().answeredBy(actor);
        actor.attemptsTo(
                Ensure.that(summary.subtotal()).isGreaterThan(BigDecimal.ZERO),
                Ensure.that(summary.tax()).isGreaterThan(BigDecimal.ZERO),
                Ensure.that(summary.total()).isEqualTo(summary.expectedTotal())
        );
    }

    @Then("{actor} should see the checkout error {string}")
    public void actorShouldSeeTheCheckoutError(Actor actor, String expectedError) {
        actor.attemptsTo(
                Ensure.that(CheckoutOverview.errorMessage()).contains(expectedError)
        );
    }

    @Then("{actor} should see the order confirmation {string}")
    public void actorShouldSeeTheOrderConfirmation(Actor actor, String expectedHeader) {
        actor.attemptsTo(
                Ensure.that(CheckoutConfirmation.header()).isEqualTo(expectedHeader)
        );
    }
}
