package automation.analyst;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Pattern;

public final class SecurityAuditService {

    private static final Gson GSON = new GsonBuilder().disableHtmlEscaping().setPrettyPrinting().create();
    private static final HttpClient HTTP = HttpClient.newBuilder()
            .connectTimeout(Duration.ofSeconds(10))
            .followRedirects(HttpClient.Redirect.NORMAL)
            .build();
    private static final Pattern SECRET_LEAK_PATTERN = Pattern.compile(
            "(AIzaSy[0-9A-Za-z_-]{20,}|AKIA[0-9A-Z]{16}|-----BEGIN (RSA|EC|PRIVATE) KEY-----|"
                    + "Exception in thread|java\\.lang\\.[A-Za-z]+Exception)"
    );
    private static final Pattern MIXED_SCRIPT_PATTERN = Pattern.compile(
            "<(?:script|iframe)[^>]+src\\s*=\\s*[\"']http://", Pattern.CASE_INSENSITIVE
    );

    private final Path reportFile;
    private volatile SecurityAuditReport latestReport;

    public SecurityAuditService(Path projectRoot) {
        this.reportFile = projectRoot.toAbsolutePath().normalize().resolve("target/security-audit.json");
    }

    public record SecurityFinding(
            String category,
            String check,
            String status,
            String severity,
            String detail,
            String remediation) {
    }

    public record SecurityAuditReport(
            String scannedAt,
            String targetUrl,
            int httpStatus,
            long latencyMs,
            int score,
            String grade,
            int passed,
            int warnings,
            int failed,
            String summary,
            List<SecurityFinding> findings) {
    }

    public SecurityAuditReport latestOrEmpty() {
        if (latestReport != null) {
            return latestReport;
        }
        if (Files.isRegularFile(reportFile)) {
            try {
                SecurityAuditReport loaded = GSON.fromJson(
                        Files.readString(reportFile, StandardCharsets.UTF_8), SecurityAuditReport.class);
                if (loaded != null) {
                    latestReport = loaded;
                    return loaded;
                }
            } catch (Exception ignored) {
                // Ignore corrupted cache file.
            }
        }
        return new SecurityAuditReport(
                "",
                "https://www.saucedemo.com",
                0,
                0L,
                0,
                "--",
                0,
                0,
                0,
                "No OWASP security audit run yet. Click Run OWASP Security Scan to inspect headers & cookies.",
                List.of()
        );
    }

    public SecurityAuditReport auditUrl(String rawUrl) {
        String url = LivePageInspector.validateUrl(rawUrl);
        long start = System.nanoTime();
        try {
            HttpRequest req = HttpRequest.newBuilder(URI.create(url))
                    .timeout(Duration.ofSeconds(12))
                    .header("User-Agent", "Aegis-QA-Studio-OWASP-Auditor/1.0")
                    .GET()
                    .build();
            HttpResponse<String> res = HTTP.send(req, HttpResponse.BodyHandlers.ofString());
            long latencyMs = Math.max(1L, (System.nanoTime() - start) / 1_000_000L);

            Map<String, List<String>> lowerHeaders = new LinkedHashMap<>();
            res.headers().map().forEach((k, v) -> lowerHeaders.put(k.toLowerCase(Locale.ROOT), v));
            SecurityAuditReport report = evaluateResponse(
                    res.uri().toString(), res.statusCode(), latencyMs, lowerHeaders, res.body());
            persist(report);
            return report;
        } catch (IOException | InterruptedException e) {
            if (e instanceof InterruptedException) {
                Thread.currentThread().interrupt();
            }
            long latencyMs = Math.max(1L, (System.nanoTime() - start) / 1_000_000L);
            List<SecurityFinding> findings = List.of(new SecurityFinding(
                    "Transport",
                    "Target Reachability",
                    "FAIL",
                    "HIGH",
                    "Could not reach " + url + ": " + e.getMessage(),
                    "Verify the URL is reachable and try again."
            ));
            return new SecurityAuditReport(
                    Instant.now().toString(), url, 0, latencyMs, 0, "F", 0, 0, 1,
                    "OWASP scan could not connect to " + url, findings);
        }
    }

    public static SecurityAuditReport evaluateResponse(
            String targetUrl,
            int statusCode,
            long latencyMs,
            Map<String, List<String>> lowerHeaders,
            String body) {
        List<SecurityFinding> findings = new ArrayList<>();
        int score = 100;

        // 1. HTTPS Transport
        boolean isHttps = targetUrl != null && targetUrl.toLowerCase(Locale.ROOT).startsWith("https://");
        if (isHttps) {
            findings.add(new SecurityFinding(
                    "Transport", "HTTPS Encryption", "PASS", "INFO",
                    "Endpoint served over encrypted HTTPS.", "Keep TLS 1.2+ enforced."));
        } else {
            score -= 25;
            findings.add(new SecurityFinding(
                    "Transport", "HTTPS Encryption", "FAIL", "HIGH",
                    "Endpoint is served over unencrypted HTTP.",
                    "Redirect all HTTP traffic to HTTPS with 301 Permanent Redirect."));
        }

        // 2. OWASP Core Security Headers
        score -= checkHeader(findings, lowerHeaders, "strict-transport-security",
                "Strict-Transport-Security (HSTS)", "HIGH", 15,
                "Strict-Transport-Security: max-age=31536000; includeSubDomains");
        score -= checkHeader(findings, lowerHeaders, "content-security-policy",
                "Content-Security-Policy (CSP)", "HIGH", 15,
                "Content-Security-Policy: default-src 'self'; object-src 'none'");
        score -= checkHeader(findings, lowerHeaders, "x-frame-options",
                "X-Frame-Options (Clickjacking)", "MEDIUM", 10,
                "X-Frame-Options: DENY");
        score -= checkHeader(findings, lowerHeaders, "x-content-type-options",
                "X-Content-Type-Options (MIME Sniffing)", "MEDIUM", 10,
                "X-Content-Type-Options: nosniff");
        score -= checkHeader(findings, lowerHeaders, "referrer-policy",
                "Referrer-Policy", "LOW", 5,
                "Referrer-Policy: strict-origin-when-cross-origin");
        score -= checkHeader(findings, lowerHeaders, "permissions-policy",
                "Permissions-Policy", "LOW", 5,
                "Permissions-Policy: camera=(), microphone=(), geolocation=()");

        // 3. Cookie Hardening
        List<String> cookies = lowerHeaders.getOrDefault("set-cookie", List.of());
        if (cookies.isEmpty()) {
            findings.add(new SecurityFinding(
                    "Session & Cookies", "Cookie Security Flags", "PASS", "INFO",
                    "No Set-Cookie headers emitted on unauthenticated page load.",
                    "Ensure session cookies set Secure, HttpOnly, and SameSite=Lax/Strict."));
        } else {
            List<String> weak = new ArrayList<>();
            for (String c : cookies) {
                String lc = c.toLowerCase(Locale.ROOT);
                if (!lc.contains("httponly") || !lc.contains("secure") || !lc.contains("samesite")) {
                    weak.add(c.split(";")[0]);
                }
            }
            if (weak.isEmpty()) {
                findings.add(new SecurityFinding(
                        "Session & Cookies", "Cookie Security Flags", "PASS", "INFO",
                        "All " + cookies.size() + " cookie(s) enforce Secure, HttpOnly & SameSite.",
                        "No action needed."));
            } else {
                score -= 10;
                findings.add(new SecurityFinding(
                        "Session & Cookies", "Cookie Security Flags", "WARN", "MEDIUM",
                        "Cookie(s) missing Secure/HttpOnly/SameSite: " + String.join(", ", weak),
                        "Add `; Secure; HttpOnly; SameSite=Strict` to all session cookies."));
            }
        }

        // 4. Server Banner Disclosure
        List<String> poweredBy = lowerHeaders.getOrDefault("x-powered-by", List.of());
        if (!poweredBy.isEmpty()) {
            score -= 5;
            findings.add(new SecurityFinding(
                    "Information Disclosure", "X-Powered-By Header", "WARN", "LOW",
                    "Server exposes technology fingerprint: " + String.join(", ", poweredBy),
                    "Strip X-Powered-By header at reverse proxy / web server."));
        } else {
            findings.add(new SecurityFinding(
                    "Information Disclosure", "X-Powered-By Header", "PASS", "INFO",
                    "No X-Powered-By framework fingerprint header exposed.", "Good security hygiene."));
        }

        // 5. Passive Body Checks (Mixed Content + Exposed Secrets/Traces)
        String safeBody = body == null ? "" : body;
        boolean hasMixed = isHttps && MIXED_SCRIPT_PATTERN.matcher(safeBody).find();
        if (hasMixed) {
            score -= 10;
            findings.add(new SecurityFinding(
                    "Content Integrity", "Mixed Content Scripts", "FAIL", "HIGH",
                    "HTTPS page references insecure http:// script or iframe.",
                    "Upgrade all embedded script and iframe URLs to https://."));
        } else {
            findings.add(new SecurityFinding(
                    "Content Integrity", "Mixed Content Scripts", "PASS", "INFO",
                    "Zero insecure http:// script or iframe references detected.", "Keep HTTPS-only assets."));
        }

        boolean hasSecret = SECRET_LEAK_PATTERN.matcher(safeBody).find();
        if (hasSecret) {
            score -= 20;
            findings.add(new SecurityFinding(
                    "Data Exposure", "Secrets & Stack Trace Scan", "FAIL", "HIGH",
                    "Potential API key, private key, or raw stack trace found in HTTP response body!",
                    "Remove secrets from client bundles and disable debug stack traces in responses."));
        } else {
            findings.add(new SecurityFinding(
                    "Data Exposure", "Secrets & Stack Trace Scan", "PASS", "INFO",
                    "No exposed cloud keys, private keys, or raw exception stack traces in response.",
                    "Continue enforcing secret scanning in CI."));
        }

        int finalScore = Math.max(0, Math.min(100, score));
        String grade = computeGrade(finalScore);
        int passed = (int) findings.stream().filter(f -> "PASS".equals(f.status())).count();
        int warnings = (int) findings.stream().filter(f -> "WARN".equals(f.status())).count();
        int failed = (int) findings.stream().filter(f -> "FAIL".equals(f.status())).count();

        String summary = String.format(
                "OWASP Audit Grade %s (%d/100) on %s — %d passed, %d warning(s), %d failed.",
                grade, finalScore, targetUrl, passed, warnings, failed
        );
        return new SecurityAuditReport(
                Instant.now().toString(),
                targetUrl,
                statusCode,
                latencyMs,
                finalScore,
                grade,
                passed,
                warnings,
                failed,
                summary,
                findings
        );
    }

    private static int checkHeader(
            List<SecurityFinding> findings,
            Map<String, List<String>> headers,
            String headerKey,
            String label,
            String severity,
            int penalty,
            String remediation) {
        List<String> values = headers.getOrDefault(headerKey, List.of());
        if (!values.isEmpty() && !values.get(0).isBlank()) {
            findings.add(new SecurityFinding(
                    "OWASP Headers", label, "PASS", "INFO",
                    "Present: " + truncate(values.get(0), 90), "Header properly configured."));
            return 0;
        }
        String status = "HIGH".equals(severity) ? "WARN" : "WARN";
        findings.add(new SecurityFinding(
                "OWASP Headers", label, status, severity,
                "Header missing from HTTP response.", "Add header -> " + remediation));
        return penalty;
    }

    private static String computeGrade(int score) {
        if (score >= 95) {
            return "A+";
        }
        if (score >= 85) {
            return "A";
        }
        if (score >= 70) {
            return "B";
        }
        if (score >= 55) {
            return "C";
        }
        if (score >= 40) {
            return "D";
        }
        return "F";
    }

    private void persist(SecurityAuditReport report) {
        this.latestReport = report;
        try {
            Files.createDirectories(reportFile.getParent());
            Files.writeString(reportFile, GSON.toJson(report), StandardCharsets.UTF_8);
        } catch (IOException ignored) {
            // Non-fatal persistence failure.
        }
    }

    private static String truncate(String s, int max) {
        return s.length() <= max ? s : s.substring(0, max - 3) + "...";
    }
}
