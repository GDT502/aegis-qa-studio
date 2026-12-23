package automation.model;

import java.math.BigDecimal;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

public record OrderSummary(BigDecimal subtotal, BigDecimal tax, BigDecimal total) {

    private static final Pattern AMOUNT_PATTERN = Pattern.compile("\\$(\\d+(?:\\.\\d{2})?)");

    public static BigDecimal parseAmount(String text) {
        if (text == null || text.isBlank()) {
            throw new IllegalArgumentException("Price text must not be blank");
        }
        Matcher matcher = AMOUNT_PATTERN.matcher(text);
        if (!matcher.find()) {
            throw new IllegalArgumentException("Could not extract dollar amount from: " + text);
        }
        return new BigDecimal(matcher.group(1));
    }

    public BigDecimal expectedTotal() {
        return subtotal.add(tax);
    }
}
