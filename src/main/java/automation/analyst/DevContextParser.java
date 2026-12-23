package automation.analyst;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

public final class DevContextParser {

    private static final Pattern DATA_TEST_ATTR =
            Pattern.compile("data-test\\s*=\\s*[\"']([^\"']+)[\"']");
    private static final Pattern ID_ATTR =
            Pattern.compile("\\bid\\s*=\\s*[\"']([A-Za-z0-9_-]+)[\"']");
    private static final Pattern HTTP_ROUTE =
            Pattern.compile("\\b(GET|POST|PUT|PATCH|DELETE)\\s+(/[A-Za-z0-9_/{}:.-]+)");

    private DevContextParser() {
    }

    public record ExtractedHooks(
            List<String> dataTestSelectors,
            List<String> idSelectors,
            List<String> apiRoutes) {

        public boolean isEmpty() {
            return dataTestSelectors.isEmpty() && idSelectors.isEmpty() && apiRoutes.isEmpty();
        }

        public List<String> summaryLines() {
            List<String> lines = new ArrayList<>();
            for (String dt : dataTestSelectors) {
                lines.add("UI hook verified in Dev diff: [data-test='" + dt + "']");
            }
            for (String id : idSelectors) {
                lines.add("DOM id verified in Dev diff: #" + id);
            }
            for (String route : apiRoutes) {
                lines.add("API route verified in Dev diff: " + route);
            }
            return lines;
        }
    }

    public static ExtractedHooks extract(String devContext) {
        if (devContext == null || devContext.isBlank()) {
            return new ExtractedHooks(List.of(), List.of(), List.of());
        }

        Set<String> dataTests = new LinkedHashSet<>();
        Matcher dtMatcher = DATA_TEST_ATTR.matcher(devContext);
        while (dtMatcher.find()) {
            dataTests.add(dtMatcher.group(1).trim());
        }

        Set<String> ids = new LinkedHashSet<>();
        Matcher idMatcher = ID_ATTR.matcher(devContext);
        while (idMatcher.find()) {
            ids.add(idMatcher.group(1).trim());
        }

        Set<String> routes = new LinkedHashSet<>();
        Matcher routeMatcher = HTTP_ROUTE.matcher(devContext);
        while (routeMatcher.find()) {
            routes.add(routeMatcher.group(1) + " " + routeMatcher.group(2));
        }

        return new ExtractedHooks(List.copyOf(dataTests), List.copyOf(ids), List.copyOf(routes));
    }

    public static String normalizeStoryTag(String rawStoryId) {
        if (rawStoryId == null || rawStoryId.isBlank()) {
            return "";
        }
        String cleaned = rawStoryId.trim().replaceFirst("^@+", "")
                .replaceAll("[^A-Za-z0-9_-]+", "-");
        return cleaned.isBlank() ? "" : "@" + cleaned;
    }

    public static String suggestDataTestSlug(String title) {
        if (title == null || title.isBlank()) {
            return "feature-control";
        }
        String slug = title.toLowerCase(Locale.ROOT)
                .replaceAll("[^a-z0-9]+", "-")
                .replaceAll("^-+|-+$", "");
        if (slug.length() > 36) {
            slug = slug.substring(0, 36).replaceAll("-+$", "");
        }
        return slug.isBlank() ? "feature-control" : slug;
    }
}
