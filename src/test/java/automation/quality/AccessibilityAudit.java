package automation.quality;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.reflect.TypeToken;
import net.serenitybdd.core.Serenity;
import net.thucydides.core.steps.StepEventBus;
import org.openqa.selenium.JavascriptExecutor;
import org.openqa.selenium.WebDriver;

import java.io.IOException;
import java.lang.reflect.Type;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

public final class AccessibilityAudit {

    private static final Gson GSON = new GsonBuilder().disableHtmlEscaping().setPrettyPrinting().create();
    private static final Path REPORT_FILE = Path.of("target/quality-a11y-report.json");
    private static final Type LIST_TYPE = new TypeToken<List<AuditSummary>>() {
    }.getType();

    private AccessibilityAudit() {
    }

    public record AuditViolation(String ruleId, String severity, String message, int count) {
    }

    public record AuditSummary(
            String timestamp,
            String pageName,
            String pageUrl,
            int criticalCount,
            int warningCount,
            List<AuditViolation> violations) {
    }

    @SuppressWarnings("unchecked")
    public static AuditSummary runOn(WebDriver driver, String pageName) {
        JavascriptExecutor js = (JavascriptExecutor) driver;
        String auditScript = """
                const issues = [];
                const add = (ruleId, severity, message, count) => {
                  if (count > 0) issues.push({ ruleId, severity, message, count });
                };

                const lang = (document.documentElement.getAttribute('lang') || '').trim();
                add('html-has-lang', 'warning', 'Document <html> element is missing a lang attribute', lang ? 0 : 1);

                const title = (document.title || '').trim();
                add('document-title', 'critical', 'Document is missing a non-empty <title>', title ? 0 : 1);

                const imgsNoAlt = Array.from(document.querySelectorAll('img'))
                  .filter(img => !img.hasAttribute('alt') || img.getAttribute('alt').trim() === '').length;
                add('image-alt', 'warning', 'Images missing descriptive alt text', imgsNoAlt);

                const inputsNoLabel = Array.from(document.querySelectorAll('input, select, textarea'))
                  .filter(el => {
                    const type = (el.getAttribute('type') || '').toLowerCase();
                    if (type === 'hidden' || type === 'submit' || type === 'button') return false;
                    const id = el.id;
                    const hasLabel = id && document.querySelector(`label[for="${CSS.escape(id)}"]`);
                    const hasAria = (el.getAttribute('aria-label') || '').trim().length > 0;
                    const hasPlaceholder = (el.getAttribute('placeholder') || '').trim().length > 0;
                    return !hasLabel && !hasAria && !hasPlaceholder;
                  }).length;
                add('input-accessible-name', 'critical', 'Form inputs missing label, aria-label, or placeholder',
                  inputsNoLabel);

                const buttonsNoText = Array.from(document.querySelectorAll('button'))
                  .filter(b => {
                    const rect = b.getBoundingClientRect();
                    if (rect.width === 0 && rect.height === 0) return false;
                    const txt = (b.innerText || '').trim();
                    const aria = (b.getAttribute('aria-label') || '').trim();
                    return !txt && !aria;
                  }).length;
                add('button-name', 'critical', 'Visible <button> elements without text or aria-label', buttonsNoText);

                const idCounts = new Map();
                document.querySelectorAll('[id]').forEach(el => {
                  if (el.id) idCounts.set(el.id, (idCounts.get(el.id) || 0) + 1);
                });
                const dupIds = Array.from(idCounts.values()).filter(c => c > 1).length;
                add('duplicate-id', 'warning', 'Duplicate DOM id attributes found', dupIds);

                return issues;
                """;

        List<Map<String, Object>> raw = (List<Map<String, Object>>) js.executeScript(auditScript);
        List<AuditViolation> violations = new ArrayList<>();
        int critical = 0;
        int warning = 0;
        if (raw != null) {
            for (Map<String, Object> item : raw) {
                String ruleId = String.valueOf(item.getOrDefault("ruleId", ""));
                String severity = String.valueOf(item.getOrDefault("severity", "warning"));
                String message = String.valueOf(item.getOrDefault("message", ""));
                int count = ((Number) item.getOrDefault("count", 0)).intValue();
                violations.add(new AuditViolation(ruleId, severity, message, count));
                if ("critical".equalsIgnoreCase(severity)) {
                    critical += count;
                } else {
                    warning += count;
                }
            }
        }

        AuditSummary summary = new AuditSummary(
                Instant.now().toString(),
                pageName,
                driver.getCurrentUrl(),
                critical,
                warning,
                violations
        );

        attachToSerenity(summary);
        persistReport(summary);
        return summary;
    }

    private static void attachToSerenity(AuditSummary summary) {
        if (!StepEventBus.getEventBus().isBaseStepListenerRegistered()) {
            return;
        }
        StringBuilder details = new StringBuilder();
        details.append("Page: ").append(summary.pageName()).append(" (").append(summary.pageUrl()).append(")\n");
        details.append("Critical Violations: ").append(summary.criticalCount())
                .append(" | Warnings: ").append(summary.warningCount()).append("\n");
        if (summary.violations().isEmpty()) {
            details.append("PASS — Zero WCAG DOM accessibility violations detected.");
        } else {
            for (AuditViolation v : summary.violations()) {
                details.append(String.format("- [%s] %s (%d): %s%n",
                        v.severity().toUpperCase(), v.ruleId(), v.count(), v.message()));
            }
        }
        Serenity.recordReportData()
                .withTitle("WCAG Accessibility Audit: " + summary.pageName())
                .andContents(details.toString());
    }

    private static synchronized void persistReport(AuditSummary summary) {
        try {
            Files.createDirectories(REPORT_FILE.getParent());
            List<AuditSummary> existing = new ArrayList<>();
            if (Files.isRegularFile(REPORT_FILE)) {
                String raw = Files.readString(REPORT_FILE, StandardCharsets.UTF_8);
                List<AuditSummary> parsed = GSON.fromJson(raw, LIST_TYPE);
                if (parsed != null) {
                    existing.addAll(parsed);
                }
            }
            existing.removeIf(item -> item.pageName().equalsIgnoreCase(summary.pageName()));
            existing.add(summary);
            Files.writeString(REPORT_FILE, GSON.toJson(existing) + System.lineSeparator(), StandardCharsets.UTF_8);
        } catch (IOException ignored) {
            // Best-effort persistence
        }
    }
}
