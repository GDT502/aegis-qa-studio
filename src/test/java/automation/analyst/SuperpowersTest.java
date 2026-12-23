package automation.analyst;

import automation.analyst.BrowserRecorderService.RecorderSnapshot;
import automation.analyst.ChaosProxyService.ChaosConfig;
import automation.analyst.ChaosProxyService.ChaosProbeResult;
import automation.analyst.ChaosProxyService.ChaosSnapshot;
import automation.analyst.CiPackService.CiPackSnapshot;
import automation.analyst.SecurityAuditService.SecurityAuditReport;
import org.junit.jupiter.api.Test;

import java.nio.file.Path;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class SuperpowersTest {

    @Test
    void browserRecorderGeneratesGherkinAndScreenplayTargets() {
        BrowserRecorderService recorder = new BrowserRecorderService(Path.of(""));
        RecorderSnapshot sample = recorder.recordSampleCheckoutFlow("https://www.saucedemo.com");
        assertEquals(7, sample.actionCount());
        assertTrue(sample.generatedFeature().contains("Feature: Recorded browser user journey"));
        assertTrue(sample.generatedFeature().contains("standard_user"));
        assertTrue(sample.generatedScreenplayJava().contains("public static final Target"));
        assertTrue(sample.generatedScreenplayJava().contains("[data-test='checkout']"));

        RecorderSnapshot cleared = recorder.clearActions();
        assertEquals(0, cleared.actionCount());
    }

    @Test
    void chaosProxyInjectsFaultsAndMeasuresLatencyLive() {
        ChaosProxyService chaos = new ChaosProxyService();
        try {
            ChaosSnapshot active = chaos.configure(new ChaosConfig(
                    true,
                    "https://www.saucedemo.com",
                    "*",
                    15,
                    100,
                    503,
                    false
            ));
            assertTrue(active.running());
            assertTrue(active.proxyUrl().startsWith("http://127.0.0.1:"));

            ChaosProbeResult probe = chaos.runResilienceProbe(3);
            assertEquals(3, probe.totalSent());
            assertEquals(3, probe.faultsObserved());
            assertEquals(0, probe.succeeded());
            assertTrue(probe.avgLatencyMs() >= 10);
        } finally {
            chaos.stopProxy();
        }
        assertFalse(chaos.snapshot().running());
    }

    @Test
    void securityAuditGradesStrongVsVulnerableResponses() {
        SecurityAuditReport strong = SecurityAuditService.evaluateResponse(
                "https://secure.example.com",
                200,
                25L,
                Map.of(
                        "strict-transport-security", List.of("max-age=31536000; includeSubDomains"),
                        "content-security-policy", List.of("default-src 'self'"),
                        "x-frame-options", List.of("DENY"),
                        "x-content-type-options", List.of("nosniff"),
                        "referrer-policy", List.of("strict-origin-when-cross-origin"),
                        "permissions-policy", List.of("camera=()"),
                        "set-cookie", List.of("sid=abc; Secure; HttpOnly; SameSite=Strict")
                ),
                "<html><body>Clean page</body></html>"
        );
        assertEquals("A+", strong.grade());
        assertEquals(100, strong.score());
        assertEquals(0, strong.failed());

        SecurityAuditReport weak = SecurityAuditService.evaluateResponse(
                "http://insecure.example.com",
                200,
                40L,
                Map.of("x-powered-by", List.of("Express")),
                "<html><body>java.lang.NullPointerException: leak</body></html>"
        );
        assertEquals("F", weak.grade());
        assertTrue(weak.failed() >= 2);
        assertTrue(weak.score() < 40);
    }

    @Test
    void ciPackInspectsDockerfileComposeAndGithubActions() {
        CiPackService ciPack = new CiPackService(Path.of(""));
        CiPackSnapshot snap = ciPack.inspect();
        assertTrue(snap.ready());
        assertEquals(3, snap.presentCount());
        assertEquals(3, snap.totalCount());
        assertTrue(snap.artifacts().stream().allMatch(a -> a.present() && a.lineCount() > 10));
    }
}
