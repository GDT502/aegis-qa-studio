package automation.model;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.NullAndEmptySource;
import org.junit.jupiter.params.provider.ValueSource;

import java.math.BigDecimal;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

class OrderSummaryTest {

    @ParameterizedTest
    @CsvSource({
            "'Item total: $29.99', 29.99",
            "'Tax: $2.40', 2.40",
            "'Total: $32.39', 32.39",
            "'$7.99', 7.99"
    })
    void parsesCurrencyAmountsFromLabels(String label, String expected) {
        assertEquals(new BigDecimal(expected), OrderSummary.parseAmount(label));
    }

    @ParameterizedTest
    @NullAndEmptySource
    @ValueSource(strings = {"   ", "Item total: free"})
    void rejectsUnparseablePriceText(String input) {
        assertThrows(IllegalArgumentException.class, () -> OrderSummary.parseAmount(input));
    }

    @Test
    void calculatesExpectedTotalAsSubtotalPlusTax() {
        OrderSummary summary = new OrderSummary(
                new BigDecimal("39.98"),
                new BigDecimal("3.20"),
                new BigDecimal("43.18")
        );
        assertEquals(0, summary.total().compareTo(summary.expectedTotal()));
    }
}
