package automation.model;

import java.util.Arrays;
import java.util.Locale;

public enum SortOrder {
    NAME_ASC("az", "Name (A to Z)"),
    NAME_DESC("za", "Name (Z to A)"),
    PRICE_LOW_TO_HIGH("lohi", "Price (low to high)"),
    PRICE_HIGH_TO_LOW("hilo", "Price (high to low)");

    private final String optionValue;
    private final String label;

    SortOrder(String optionValue, String label) {
        this.optionValue = optionValue;
        this.label = label;
    }

    public String optionValue() {
        return optionValue;
    }

    public String label() {
        return label;
    }

    public static SortOrder fromDescription(String description) {
        if (description == null || description.isBlank()) {
            throw new IllegalArgumentException("Sort order description must not be blank");
        }
        String normalized = description.trim().toLowerCase(Locale.ROOT);
        return Arrays.stream(values())
                .filter(order -> order.label.toLowerCase(Locale.ROOT).equals(normalized)
                        || order.optionValue.equals(normalized))
                .findFirst()
                .orElseThrow(() -> new IllegalArgumentException("Unknown sort order: " + description));
    }
}
