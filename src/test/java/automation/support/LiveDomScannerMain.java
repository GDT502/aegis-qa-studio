package automation.support;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import org.openqa.selenium.By;
import org.openqa.selenium.JavascriptExecutor;
import org.openqa.selenium.WebDriver;
import org.openqa.selenium.firefox.FirefoxDriver;
import org.openqa.selenium.firefox.FirefoxOptions;

import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

public final class LiveDomScannerMain {

    private static final Gson GSON = new GsonBuilder().disableHtmlEscaping().create();

    private LiveDomScannerMain() {
    }

    public static void main(String[] args) {
        if (args.length < 1 || args[0].isBlank()) {
            System.err.println("Usage: LiveDomScannerMain <url> [loginAsStandardUser]");
            System.exit(1);
        }
        String targetUrl = args[0].trim();
        boolean login = args.length >= 2 && Boolean.parseBoolean(args[1]);

        FirefoxOptions options = new FirefoxOptions();
        options.addArguments("--headless");
        options.addArguments("--width=1440");
        options.addArguments("--height=900");

        WebDriver driver = null;
        try {
            driver = new FirefoxDriver(options);
            driver.manage().timeouts().pageLoadTimeout(Duration.ofSeconds(20));
            driver.manage().timeouts().implicitlyWait(Duration.ofSeconds(3));

            if (login && targetUrl.contains("saucedemo.com")) {
                driver.get("https://www.saucedemo.com/");
                driver.findElement(By.cssSelector("[data-test='username']")).sendKeys("standard_user");
                driver.findElement(By.cssSelector("[data-test='password']")).sendKeys("secret_sauce");
                driver.findElement(By.cssSelector("[data-test='login-button']")).click();
                if (!targetUrl.equals("https://www.saucedemo.com")
                        && !targetUrl.equals("https://www.saucedemo.com/")) {
                    driver.get(targetUrl);
                }
            } else {
                driver.get(targetUrl);
            }

            JavascriptExecutor js = (JavascriptExecutor) driver;
            String script = """
                    const nodes = Array.from(document.querySelectorAll(
                      'button, input, select, textarea, a[href], [data-test], [role="button"]'
                    ));
                    const seen = new Set();
                    const out = [];
                    for (const el of nodes) {
                      const rect = el.getBoundingClientRect();
                      const style = window.getComputedStyle(el);
                      if (style.display === 'none' || style.visibility === 'hidden'
                          || (rect.width === 0 && rect.height === 0)) continue;
                      const dt = el.getAttribute('data-test') || '';
                      const id = el.id || '';
                      const name = el.getAttribute('name') || '';
                      const aria = el.getAttribute('aria-label') || '';
                      const type = el.getAttribute('type') || '';
                      const text = (el.innerText || el.value || el.getAttribute('placeholder') || '')
                        .trim().replace(/\\s+/g, ' ').slice(0, 60);
                      const selector = dt ? `[data-test='${dt}']`
                        : (id ? `#${id}` : (name ? `[name='${name}']` : ''));
                      const key = selector || (el.tagName + ':' + text);
                      if (!key || seen.has(key)) continue;
                      seen.add(key);
                      out.push({
                        tag: el.tagName.toLowerCase(),
                        dataTest: dt,
                        id: id,
                        name: name,
                        ariaLabel: aria,
                        type: type,
                        text: text,
                        selector: selector
                      });
                      if (out.length >= 45) break;
                    }
                    return out;
                    """;

            @SuppressWarnings("unchecked")
            List<Map<String, Object>> elements = (List<Map<String, Object>>) js.executeScript(script);
            Map<String, Object> payload = new LinkedHashMap<>();
            payload.put("url", driver.getCurrentUrl());
            payload.put("title", driver.getTitle());
            payload.put("elements", elements == null ? new ArrayList<>() : elements);

            System.out.println("===DOM_SCAN_JSON_START===");
            System.out.println(GSON.toJson(payload));
            System.out.println("===DOM_SCAN_JSON_END===");
        } catch (Exception e) {
            System.err.println("DOM scan failed: " + e.getMessage());
            System.exit(2);
        } finally {
            if (driver != null) {
                driver.quit();
            }
        }
    }
}
