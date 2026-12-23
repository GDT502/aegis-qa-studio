package automation.healing;

public record DomCandidate(
        String tag,
        String id,
        String name,
        String dataTest,
        String ariaLabel,
        String placeholder,
        String type,
        String text,
        String cssSelector) {

    public String summaryLine() {
        StringBuilder sb = new StringBuilder();
        sb.append("<").append(tag);
        appendAttr(sb, "data-test", dataTest);
        appendAttr(sb, "id", id);
        appendAttr(sb, "name", name);
        appendAttr(sb, "type", type);
        appendAttr(sb, "aria-label", ariaLabel);
        appendAttr(sb, "placeholder", placeholder);
        sb.append(">");
        if (text != null && !text.isBlank()) {
            sb.append(" text=\"").append(text).append("\"");
        }
        sb.append(" | css=").append(cssSelector);
        return sb.toString();
    }

    private static void appendAttr(StringBuilder sb, String attrName, String value) {
        if (value != null && !value.isBlank()) {
            sb.append(" ").append(attrName).append("=\"").append(value).append("\"");
        }
    }
}
