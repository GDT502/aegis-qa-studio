package automation.analyst;

import automation.analyst.AnalystModels.StepPattern;
import automation.analyst.DevContextParser.ExtractedHooks;

import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

public final class StepDefinitionScaffolder {

    private static final Pattern QUOTED_ARG = Pattern.compile("\"([^\"]*)\"");
    private static final Pattern ANGLE_ARG = Pattern.compile("<([^>]+)>");
    private static final Pattern ACTOR_PREFIX =
            Pattern.compile("^(?:Sarah|Colin|I|he|she|they|He|She|They|the shopper|the user)\\b");

    private StepDefinitionScaffolder() {
    }

    public static String toStepClassName(String filenameOrTitle) {
        if (filenameOrTitle == null || filenameOrTitle.isBlank()) {
            return "GeneratedStorySteps";
        }
        String base = filenameOrTitle.trim().replaceAll("\\.feature$", "").replaceAll("Steps$", "");
        String[] parts = base.replaceAll("([a-z0-9])([A-Z])", "$1 $2").split("[^A-Za-z0-9]+");
        StringBuilder sb = new StringBuilder();
        for (String part : parts) {
            if (!part.isBlank()) {
                sb.append(Character.toUpperCase(part.charAt(0)));
                if (part.length() > 1) {
                    sb.append(part.substring(1).toLowerCase(Locale.ROOT));
                }
            }
        }
        String raw = sb.toString();
        if (raw.isBlank() || !Character.isLetter(raw.charAt(0))) {
            raw = "GeneratedStory";
        }
        if (raw.length() > 40) {
            raw = raw.substring(0, 40);
        }
        return raw + "Steps";
    }

    public static String scaffoldClass(String rawClassName, List<String> stepLines) {
        return scaffoldClass(rawClassName, stepLines, null, false, List.of());
    }

    public static String scaffoldClass(
            String rawClassName,
            List<String> stepLines,
            ExtractedHooks devHooks,
            boolean readyForQa) {
        return scaffoldClass(rawClassName, stepLines, devHooks, readyForQa, List.of());
    }

    public static boolean isAlreadyDefined(String rawStepLine, Collection<StepPattern> existingPatterns) {
        if (rawStepLine == null || rawStepLine.isBlank() || existingPatterns == null || existingPatterns.isEmpty()) {
            return false;
        }
        String line = rawStepLine.trim().replaceFirst("^[-*•]+\\s*", "");
        String body = stripKeyword(line);
        if (body.isBlank()) {
            return false;
        }
        String candidateExpr = normalizePatternForCompare(toCucumberPattern("When", body).expression());
        for (StepPattern existing : existingPatterns) {
            if (matchesExistingPattern(candidateExpr, existing.expression())) {
                return true;
            }
        }
        return false;
    }

    public static boolean matchesExistingPattern(String candidateExpression, String existingExpression) {
        String candidate = normalizePatternForCompare(candidateExpression);
        String existing = normalizePatternForCompare(existingExpression);
        if (candidate.isEmpty() || existing.isEmpty()) {
            return false;
        }
        if (candidate.equals(existing)) {
            return true;
        }
        return compileCucumberExpression(existing).matcher(candidate).matches()
                || compileCucumberExpression(candidate).matcher(existing).matches();
    }

    private static Pattern compileCucumberExpression(String normalizedExpression) {
        StringBuilder regex = new StringBuilder("^");
        int i = 0;
        while (i < normalizedExpression.length()) {
            if (normalizedExpression.startsWith("{int}", i) || normalizedExpression.startsWith("{long}", i)) {
                regex.append("(?:\\{int\\}|\\{long\\}|-?\\d+)");
                i += normalizedExpression.startsWith("{int}", i) ? 5 : 6;
            } else if (normalizedExpression.startsWith("{double}", i)
                    || normalizedExpression.startsWith("{float}", i)) {
                regex.append("(?:\\{double\\}|\\{float\\}|-?\\d+(?:\\.\\d+)?)");
                i += normalizedExpression.startsWith("{double}", i) ? 8 : 7;
            } else if (normalizedExpression.startsWith("{string}", i)) {
                regex.append("(?:\\{string\\}|\"[^\"]*\")");
                i += 8;
            } else if (normalizedExpression.startsWith("{actor}", i)) {
                regex.append("(?:\\{actor\\}|[a-z]+(?:\\s+[a-z]+)?)");
                i += 7;
            } else if (normalizedExpression.startsWith("{word}", i)) {
                regex.append("(?:\\{word\\}|\\S+)");
                i += 6;
            } else {
                regex.append(Pattern.quote(String.valueOf(normalizedExpression.charAt(i))));
                i++;
            }
        }
        regex.append("$");
        return Pattern.compile(regex.toString());
    }

    public static String scaffoldClass(
            String rawClassName,
            List<String> stepLines,
            ExtractedHooks devHooks,
            boolean readyForQa,
            Collection<StepPattern> existingPatterns) {
        if (stepLines == null || stepLines.isEmpty()) {
            return "";
        }

        List<String> existingExprs = new ArrayList<>();
        if (existingPatterns != null) {
            for (StepPattern pattern : existingPatterns) {
                existingExprs.add(pattern.expression());
            }
        }

        String className = toStepClassName(rawClassName);
        Map<String, ParsedStep> uniqueSteps = new LinkedHashMap<>();
        String currentKeyword = "When";

        for (String rawLine : stepLines) {
            if (rawLine == null || rawLine.isBlank()) {
                continue;
            }
            String line = rawLine.trim().replaceFirst("^[-*•]+\\s*", "");
            String keyword = extractKeyword(line);
            String body = stripKeyword(line);
            if ("Given".equals(keyword) || "When".equals(keyword) || "Then".equals(keyword)) {
                currentKeyword = keyword;
            }
            if (body.isBlank()) {
                continue;
            }
            ParsedStep parsed = toCucumberPattern(currentKeyword, body);
            boolean alreadyDefined = existingExprs.stream()
                    .anyMatch(existing -> matchesExistingPattern(parsed.expression(), existing));
            if (alreadyDefined) {
                continue;
            }
            uniqueSteps.putIfAbsent(parsed.annotationKey(), parsed);
        }

        if (uniqueSteps.isEmpty()) {
            return "";
        }

        Set<String> usedKeywords = new LinkedHashSet<>();
        boolean usesActor = false;
        boolean usesLiveSelectors = false;
        boolean usesClick = false;
        boolean usesEnsure = false;
        boolean usesFallback = false;

        Map<String, String> matchedSelectors = new LinkedHashMap<>();
        for (ParsedStep step : uniqueSteps.values()) {
            usedKeywords.add(step.keyword());
            if (step.hasActor()) {
                usesActor = true;
            }
            String matched = readyForQa ? matchHookSelector(step.expression(), devHooks) : "";
            if (!matched.isBlank() && step.hasActor()) {
                matchedSelectors.put(step.annotationKey(), matched);
                usesLiveSelectors = true;
                if ("Then".equals(step.keyword())) {
                    usesEnsure = true;
                } else {
                    usesClick = true;
                }
            } else {
                usesFallback = true;
            }
        }

        StringBuilder java = new StringBuilder();
        java.append("package automation.stepdefinitions;\n\n");
        if (usesLiveSelectors) {
            java.append("import automation.healing.SelfHealingTarget;\n");
        }
        if (usesFallback) {
            java.append("import automation.support.FeatureAvailability;\n");
        }
        if (usedKeywords.contains("Given")) {
            java.append("import io.cucumber.java.en.Given;\n");
        }
        if (usedKeywords.contains("Then")) {
            java.append("import io.cucumber.java.en.Then;\n");
        }
        if (usedKeywords.contains("When")) {
            java.append("import io.cucumber.java.en.When;\n");
        }
        if (usesActor) {
            java.append("import net.serenitybdd.screenplay.Actor;\n");
        }
        if (usesClick) {
            java.append("import net.serenitybdd.screenplay.actions.Click;\n");
        }
        if (usesEnsure) {
            java.append("import net.serenitybdd.screenplay.ensure.Ensure;\n");
            java.append("import net.serenitybdd.screenplay.questions.Visibility;\n");
        }
        if (usesLiveSelectors) {
            java.append("import net.serenitybdd.screenplay.targets.Target;\n");
            java.append("import net.serenitybdd.screenplay.waits.WaitUntil;\n");
            java.append("import org.openqa.selenium.By;\n");
            java.append("\nimport static net.serenitybdd.screenplay.matchers.WebElementStateMatchers.isVisible;\n");
        }
        java.append("\npublic class ").append(className).append(" {\n");

        Set<String> usedMethodNames = new LinkedHashSet<>();
        int index = 1;
        for (ParsedStep step : uniqueSteps.values()) {
            String methodName = uniqueMethodName(step.methodName(), usedMethodNames, index++);
            java.append("\n");
            appendWrappedAnnotation(java, step.keyword(), escapeCucumberAndJava(step.expression()));
            java.append("    public void ").append(methodName).append("(");
            java.append(String.join(", ", step.javaParams()));
            java.append(") {\n");
            String selector = matchedSelectors.get(step.annotationKey());
            if (selector != null) {
                java.append("        Target element = SelfHealingTarget.the(\n");
                java.append("                \"").append(escapeJava(truncate(step.expression(), 50))).append("\",\n");
                java.append("                By.cssSelector(\"").append(escapeJava(selector)).append("\")\n");
                java.append("        );\n");
                if ("Then".equals(step.keyword())) {
                    java.append("        actor.attemptsTo(\n");
                    java.append("                WaitUntil.the(element, isVisible()),\n");
                    java.append("                Ensure.that(Visibility.of(element)).isTrue()\n");
                    java.append("        );\n");
                } else {
                    java.append("        actor.attemptsTo(\n");
                    java.append("                WaitUntil.the(element, isVisible()),\n");
                    java.append("                Click.on(element)\n");
                    java.append("        );\n");
                }
            } else {
                java.append("        FeatureAvailability.requireNotYetBuilt(\n");
                java.append("                \"").append(escapeJava(truncate(step.expression(), 60))).append("\",\n");
                java.append("                \"Implement Screenplay action/assertion for this generated step\"\n");
                java.append("        );\n");
            }
            java.append("    }\n");
        }

        java.append("}\n");
        return java.toString();
    }

    private static String matchHookSelector(String expression, ExtractedHooks hooks) {
        if (hooks == null || hooks.isEmpty()) {
            return "";
        }
        String lowerExpr = expression.toLowerCase(Locale.ROOT);
        String bestSelector = "";
        int bestScore = 0;

        for (String dt : hooks.dataTestSelectors()) {
            int score = tokenOverlap(lowerExpr, dt);
            if (score > bestScore) {
                bestScore = score;
                bestSelector = "[data-test='" + dt + "']";
            }
        }
        for (String id : hooks.idSelectors()) {
            int score = tokenOverlap(lowerExpr, id);
            if (score > bestScore) {
                bestScore = score;
                bestSelector = "#" + id;
            }
        }
        return bestScore > 0 ? bestSelector : "";
    }

    private static int tokenOverlap(String expr, String selectorValue) {
        int hits = 0;
        for (String token : selectorValue.toLowerCase(Locale.ROOT).split("[^a-z0-9]+")) {
            if (token.length() >= 3 && expr.contains(token)) {
                hits++;
            }
        }
        return hits;
    }

    private static ParsedStep toCucumberPattern(String keyword, String body) {
        String working = body.trim();
        boolean hasActor = false;
        List<String> params = new ArrayList<>();

        Matcher actorMatcher = ACTOR_PREFIX.matcher(working);
        if (actorMatcher.find()) {
            hasActor = true;
            working = "{actor}" + working.substring(actorMatcher.end());
            params.add("Actor actor");
        }

        StringBuilder expr = new StringBuilder();
        int argIndex = 1;
        Matcher quoted = QUOTED_ARG.matcher(working);
        int lastEnd = 0;
        while (quoted.find()) {
            expr.append(working, lastEnd, quoted.start()).append("{string}");
            params.add("String arg" + argIndex++);
            lastEnd = quoted.end();
        }
        expr.append(working.substring(lastEnd));

        String afterQuoted = expr.toString();
        StringBuilder finalExpr = new StringBuilder();
        Matcher angle = ANGLE_ARG.matcher(afterQuoted);
        lastEnd = 0;
        while (angle.find()) {
            finalExpr.append(afterQuoted, lastEnd, angle.start()).append("{string}");
            params.add("String arg" + argIndex++);
            lastEnd = angle.end();
        }
        finalExpr.append(afterQuoted.substring(lastEnd));

        String expression = finalExpr.toString().replaceAll("\\s+", " ").trim();
        String methodName = buildMethodName(keyword, expression);
        return new ParsedStep(keyword, expression, methodName, hasActor, params);
    }

    private static String normalizePatternForCompare(String expression) {
        if (expression == null) {
            return "";
        }
        return expression.replace("\\(", "(")
                .replace("\\)", ")")
                .replaceAll("\\s+", " ")
                .trim()
                .toLowerCase(Locale.ROOT);
    }

    private static String extractKeyword(String line) {
        if (line.startsWith("Given ")) {
            return "Given";
        }
        if (line.startsWith("When ")) {
            return "When";
        }
        if (line.startsWith("Then ")) {
            return "Then";
        }
        if (line.startsWith("And ")) {
            return "And";
        }
        if (line.startsWith("But ")) {
            return "But";
        }
        return "";
    }

    private static String stripKeyword(String line) {
        return line.replaceFirst("^(?:Given|When|Then|And|But)\\s+", "").trim();
    }

    private static String buildMethodName(String keyword, String expression) {
        String cleaned = expression.replace("{actor}", "actor")
                .replace("{string}", "value")
                .replace("{int}", "count");
        String[] words = cleaned.split("[^A-Za-z0-9]+");
        StringBuilder sb = new StringBuilder(keyword.toLowerCase(Locale.ROOT));
        int added = 0;
        for (String word : words) {
            if (!word.isBlank() && added < 6) {
                sb.append(Character.toUpperCase(word.charAt(0)));
                if (word.length() > 1) {
                    sb.append(word.substring(1).toLowerCase(Locale.ROOT));
                }
                added++;
            }
        }
        return sb.toString();
    }

    private static String uniqueMethodName(String base, Set<String> used, int fallbackIndex) {
        String candidate = base.isBlank() ? "generatedStep" + fallbackIndex : base;
        if (used.add(candidate)) {
            return candidate;
        }
        String numbered = candidate + fallbackIndex;
        used.add(numbered);
        return numbered;
    }

    private static void appendWrappedAnnotation(StringBuilder java, String keyword, String escapedExpr) {
        String singleLine = "    @" + keyword + "(\"" + escapedExpr + "\")";
        if (singleLine.length() <= 116) {
            java.append(singleLine).append("\n");
            return;
        }
        int splitAt = escapedExpr.lastIndexOf(' ', 75);
        if (splitAt <= 10) {
            splitAt = Math.min(75, escapedExpr.length());
        } else {
            splitAt += 1;
        }
        String first = escapedExpr.substring(0, splitAt);
        String rest = escapedExpr.substring(splitAt);
        java.append("    @").append(keyword).append("(\"").append(first).append("\"\n");
        java.append("            + \"").append(rest).append("\")\n");
    }

    private static String escapeCucumberAndJava(String value) {
        String escapedParens = value
                .replace("(", "\\(")
                .replace(")", "\\)");
        return escapeJava(escapedParens);
    }

    private static String escapeJava(String value) {
        return value.replace("\\", "\\\\").replace("\"", "\\\"");
    }

    private static String truncate(String text, int maxLen) {
        return text.length() <= maxLen ? text : text.substring(0, maxLen).trim();
    }

    private record ParsedStep(
            String keyword,
            String expression,
            String methodName,
            boolean hasActor,
            List<String> javaParams) {

        String annotationKey() {
            return keyword + "::" + expression;
        }
    }
}
