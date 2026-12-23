package automation.model;

import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.NullAndEmptySource;
import org.junit.jupiter.params.provider.ValueSource;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

class SortOrderTest {

    @ParameterizedTest
    @CsvSource({
            "Name (A to Z), NAME_ASC",
            "az, NAME_ASC",
            "Name (Z to A), NAME_DESC",
            "za, NAME_DESC",
            "Price (low to high), PRICE_LOW_TO_HIGH",
            "lohi, PRICE_LOW_TO_HIGH",
            "Price (high to low), PRICE_HIGH_TO_LOW",
            "hilo, PRICE_HIGH_TO_LOW"
    })
    void resolvesSortOrderByLabelOrValue(String description, SortOrder expected) {
        assertEquals(expected, SortOrder.fromDescription(description));
    }

    @ParameterizedTest
    @NullAndEmptySource
    @ValueSource(strings = {"   ", "popularity"})
    void rejectsUnsupportedSortOrder(String description) {
        assertThrows(IllegalArgumentException.class, () -> SortOrder.fromDescription(description));
    }
}
