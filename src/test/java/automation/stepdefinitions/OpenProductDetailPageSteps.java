package automation.stepdefinitions;

import automation.model.UserAccount;
import automation.navigation.NavigateTo;
import automation.questions.CartBadge;
import automation.questions.InventoryCatalog;
import automation.support.FeatureAvailability;
import automation.tasks.AddItemToCart;
import automation.tasks.Authenticate;
import automation.ui.InventoryPage;
import automation.ui.ProductDetailPage;
import io.cucumber.java.en.Given;
import io.cucumber.java.en.Then;
import io.cucumber.java.en.When;
import net.serenitybdd.screenplay.Actor;
import net.serenitybdd.screenplay.actions.Click;
import net.serenitybdd.screenplay.actors.OnStage;
import net.serenitybdd.screenplay.ensure.Ensure;
import net.serenitybdd.screenplay.questions.Text;
import net.serenitybdd.screenplay.waits.WaitUntil;

import static net.serenitybdd.screenplay.matchers.WebElementStateMatchers.isClickable;
import static net.serenitybdd.screenplay.matchers.WebElementStateMatchers.isVisible;

public class OpenProductDetailPageSteps {

    private static final String DEFAULT_PRODUCT = "Sauce Labs Backpack";
    private static final String INITIAL_CART_COUNT_KEY = "initialCartCount";

    @Given("{actor} is logged in on the product catalog page")
    public void givenActorIsLoggedInOnThe(Actor actor) {
        actor.wasAbleTo(
                NavigateTo.theSauceDemoLoginPage(),
                Authenticate.as(UserAccount.STANDARD_USER),
                WaitUntil.the(InventoryPage.PAGE_TITLE, isVisible())
        );
    }

    @When("{actor} clicks on a product name \\(e.g., {string}\\)")
    public void whenActorClicksOnAProductName(Actor actor, String productName) {
        actor.attemptsTo(
                WaitUntil.the(InventoryPage.PRODUCT_TITLE_LINK_FOR.of(productName), isClickable()),
                Click.on(InventoryPage.PRODUCT_TITLE_LINK_FOR.of(productName)),
                WaitUntil.the(ProductDetailPage.BACK_TO_PRODUCTS_BUTTON, isVisible())
        );
    }

    @Then("{actor} is taken to the product detail page displaying the product's title, "
            + "description, and price \\($29.99\\).")
    public void thenActorIsTakenToTheProduct(Actor actor) {
        actor.attemptsTo(
                Ensure.that(Text.of(ProductDetailPage.PRODUCT_NAME)).isEqualTo(DEFAULT_PRODUCT),
                Ensure.that(Text.of(ProductDetailPage.PRODUCT_DESCRIPTION)).isNotBlank(),
                Ensure.that(Text.of(ProductDetailPage.PRODUCT_PRICE)).isEqualTo("$29.99")
        );
    }

    @Given("{actor} is viewing a product detail page")
    public void givenActorIsViewingAProductDetail(Actor actor) {
        givenActorIsLoggedInOnThe(actor);
        whenActorClicksOnAProductName(actor, DEFAULT_PRODUCT);
        actor.remember(INITIAL_CART_COUNT_KEY, CartBadge.itemCount().answeredBy(actor));
    }

    @When("{actor} clicks the {string} button")
    public void whenActorClicksTheValueButton(Actor actor, String buttonLabel) {
        if ("Remove".equalsIgnoreCase(buttonLabel)) {
            actor.attemptsTo(
                    WaitUntil.the(ProductDetailPage.REMOVE_BUTTON, isClickable()),
                    Click.on(ProductDetailPage.REMOVE_BUTTON)
            );
        } else {
            actor.attemptsTo(
                    WaitUntil.the(ProductDetailPage.ADD_TO_CART_BUTTON, isClickable()),
                    Click.on(ProductDetailPage.ADD_TO_CART_BUTTON)
            );
        }
    }

    @Then("the button changes to {string} and the shopping cart badge count increments by 1.")
    public void thenTheButtonChangesToValueAnd(String expectedLabel) {
        Actor actor = OnStage.theActorInTheSpotlight();
        Integer previousCount = actor.recall(INITIAL_CART_COUNT_KEY);
        int expectedCount = (previousCount == null ? 0 : previousCount) + 1;
        actor.attemptsTo(
                WaitUntil.the(ProductDetailPage.REMOVE_BUTTON, isVisible()),
                Ensure.that(Text.of(ProductDetailPage.REMOVE_BUTTON)).isEqualToIgnoringCase(expectedLabel),
                Ensure.that(CartBadge.itemCount()).isEqualTo(expectedCount)
        );
    }

    @Given("{actor} has added a product to my cart from its detail page")
    public void givenActorHasAddedAProductTo(Actor actor) {
        givenActorIsViewingAProductDetail(actor);
        actor.attemptsTo(
                Click.on(ProductDetailPage.ADD_TO_CART_BUTTON),
                WaitUntil.the(ProductDetailPage.REMOVE_BUTTON, isVisible()),
                Ensure.that(CartBadge.itemCount()).isEqualTo(1)
        );
    }

    @When("{actor} clicks the {string} button on the detail page")
    public void whenActorClicksTheValueButtonOn(Actor actor, String buttonLabel) {
        whenActorClicksTheValueButton(actor, buttonLabel);
    }

    @Then("the button changes back to {string} and the cart badge updates accordingly.")
    public void thenTheButtonChangesBackToValue(String expectedLabel) {
        Actor actor = OnStage.theActorInTheSpotlight();
        actor.attemptsTo(
                WaitUntil.the(ProductDetailPage.ADD_TO_CART_BUTTON, isVisible()),
                Ensure.that(Text.of(ProductDetailPage.ADD_TO_CART_BUTTON)).isEqualToIgnoringCase(expectedLabel),
                Ensure.that(CartBadge.itemCount()).isEqualTo(0)
        );
    }

    @Given("{actor} is on a product detail page")
    public void givenActorIsOnAProductDetail(Actor actor) {
        givenActorIsLoggedInOnThe(actor);
        actor.wasAbleTo(AddItemToCart.named("Sauce Labs Bike Light"));
        actor.remember(INITIAL_CART_COUNT_KEY, CartBadge.itemCount().answeredBy(actor));
        whenActorClicksOnAProductName(actor, DEFAULT_PRODUCT);
    }

    @When("{actor} clicks {string}")
    public void whenActorClicksValue(Actor actor, String buttonLabel) {
        actor.attemptsTo(
                WaitUntil.the(ProductDetailPage.BACK_TO_PRODUCTS_BUTTON, isClickable()),
                Click.on(ProductDetailPage.BACK_TO_PRODUCTS_BUTTON),
                WaitUntil.the(InventoryPage.PAGE_TITLE, isVisible())
        );
    }

    @Then("{actor} is returned to the main {string} catalog page with my cart state preserved.")
    public void thenActorIsReturnedToTheMain(Actor actor, String expectedTitle) {
        Integer expectedCount = actor.recall(INITIAL_CART_COUNT_KEY);
        actor.attemptsTo(
                Ensure.that(InventoryCatalog.pageTitle()).isEqualTo(expectedTitle),
                Ensure.that(CartBadge.itemCount()).isEqualTo(expectedCount == null ? 0 : expectedCount)
        );
    }

    @When("{actor} scrolls to the reviews section")
    public void whenActorScrollsToTheReviewsSection(Actor actor) {
        FeatureAvailability.requirePresent(
                actor,
                ProductDetailPage.REVIEWS_SECTION,
                "Customer Reviews & Star Ratings"
        );
    }

    @Then("{actor} should see the average star rating and customer reviews for that product.")
    public void thenActorShouldSeeTheAverageStar(Actor actor) {
        FeatureAvailability.requirePresent(
                actor,
                ProductDetailPage.REVIEWS_SECTION,
                "Customer Reviews & Star Ratings"
        );
    }
}
