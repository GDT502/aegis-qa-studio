package automation.stepdefinitions;

import automation.model.OrderSummary;
import automation.questions.CheckoutOverview;
import automation.questions.LoginErrorMessage;
import automation.support.SyntheticTestDataLoader;
import automation.support.SyntheticTestDataLoader.AuthFuzzRecord;
import automation.support.SyntheticTestDataLoader.CheckoutFixtureRecord;
import automation.tasks.AddItemToCart;
import automation.tasks.Authenticate;
import automation.tasks.ConfirmOrder;
import automation.tasks.OpenCart;
import automation.tasks.ProceedToCheckout;
import automation.tasks.SubmitCustomerDetails;
import io.cucumber.java.en.When;
import net.serenitybdd.core.Serenity;
import net.serenitybdd.screenplay.Actor;
import net.serenitybdd.screenplay.ensure.Ensure;
import net.thucydides.core.steps.StepEventBus;

import java.util.List;

public class SyntheticTestDataSteps {

    @When("{actor} completes checkout using the latest synthesized ecommerce test data")
    public void actorCompletesCheckoutUsingSynthesizedData(Actor actor) {
        CheckoutFixtureRecord record = SyntheticTestDataLoader.loadLatestCheckoutRecord();
        recordSerenityEvidence(
                "Synthetic Checkout Dataset: " + record.datasetId(),
                String.format(
                        "Source: %s%nOrder ID: %s%nCustomer: %s %s (%s)%nItem: %s",
                        record.fromSavedFixture()
                                ? "src/test/resources/testdata/ecommerce_fixture.json"
                                : "Built-in default fallback (save a fixture in Test Data Graph to override)",
                        record.orderId(),
                        record.customer().firstName(),
                        record.customer().lastName(),
                        record.customer().postalCode(),
                        record.itemName()
                )
        );

        actor.attemptsTo(
                AddItemToCart.named(record.itemName()),
                OpenCart.now(),
                ProceedToCheckout.now(),
                SubmitCustomerDetails.forCustomer(record.customer())
        );

        OrderSummary summary = actor.asksFor(CheckoutOverview.summary());
        actor.attemptsTo(
                Ensure.that(summary.expectedTotal()).isEqualTo(summary.total()),
                ConfirmOrder.now()
        );
    }

    @When("{actor} tests synthesized negative and fuzz accounts from the latest auth fixture")
    public void actorTestsSynthesizedAuthFuzzAccounts(Actor actor) {
        List<AuthFuzzRecord> records = SyntheticTestDataLoader.loadLatestAuthFuzzRecords();
        AuthFuzzRecord sample = records.get(0);
        recordSerenityEvidence(
                "Synthetic Auth Dataset: " + sample.datasetId(),
                String.format(
                        "Source: %s%nCase: %s%nUsername: %s%nTotal negative/fuzz records in fixture: %d",
                        sample.fromSavedFixture()
                                ? "src/test/resources/testdata/authentication_fixture.json"
                                : "Built-in default fallback (save an auth fixture in Test Data Graph to override)",
                        sample.caseName(),
                        sample.username(),
                        records.size()
                )
        );

        actor.attemptsTo(
                Authenticate.withCredentials(sample.username(), sample.password()),
                Ensure.that(LoginErrorMessage.displayed()).isNotBlank()
        );
    }

    private static void recordSerenityEvidence(String title, String content) {
        if (StepEventBus.getEventBus().isBaseStepListenerRegistered()) {
            Serenity.recordReportData().withTitle(title).andContents(content);
        }
    }
}
