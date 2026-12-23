package automation.support;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import org.openqa.selenium.JavascriptExecutor;
import org.openqa.selenium.WebDriver;
import org.openqa.selenium.WebDriverException;
import org.openqa.selenium.firefox.FirefoxDriver;
import org.openqa.selenium.firefox.FirefoxOptions;

import java.time.Duration;
import java.util.List;
import java.util.Map;

public final class LiveRecorderMain {

    private static final Gson GSON = new GsonBuilder().disableHtmlEscaping().create();

    private static final String INJECT_SCRIPT = """
            if (!window.__serenityRecInstalled) {
              window.__serenityRecInstalled = true;
              window.__serenityRecQueue = window.__serenityRecQueue || [];
              const bestLocator = (el) => {
                if (!el || el.nodeType !== 1) return '';
                const dt = el.getAttribute('data-test') || el.getAttribute('data-testid');
                if (dt) return `[data-test='${dt}']`;
                if (el.id) return `#${el.id}`;
                const nm = el.getAttribute('name');
                if (nm) return `[name='${nm}']`;
                const aria = el.getAttribute('aria-label');
                if (aria) return `[aria-label='${aria.replace(/'/g, '')}']`;
                const cls = (el.className && typeof el.className === 'string')
                  ? el.className.trim().split(/\\s+/).slice(0, 2).join('.') : '';
                return cls ? `${el.tagName.toLowerCase()}.${cls}` : el.tagName.toLowerCase();
              };
              const bestLabel = (el) => {
                const raw = el.getAttribute('aria-label')
                  || el.getAttribute('placeholder')
                  || (el.innerText || '').trim().split('\\n')[0]
                  || el.getAttribute('data-test')
                  || el.id
                  || el.getAttribute('name')
                  || el.tagName.toLowerCase();
                return String(raw).trim().replace(/\\s+/g, ' ').slice(0, 55);
              };
              const banner = document.createElement('div');
              banner.id = '__serenity_rec_banner';
              banner.textContent = '● Serenity Click-to-Gherkin Recorder Active';
              banner.style.cssText = 'position:fixed;bottom:10px;right:10px;z-index:2147483647;'
                + 'background:#0f172a;color:#38bdf8;border:1px solid #38bdf8;padding:6px 12px;'
                + 'border-radius:999px;font:600 12px system-ui,sans-serif;pointer-events:none;'
                + 'box-shadow:0 6px 18px rgba(0,0,0,0.45);';
              if (document.body) document.body.appendChild(banner);
              document.addEventListener('click', (e) => {
                const el = e.target.closest('button,a,input,select,[data-test],[role="button"]') || e.target;
                if (!el || el.id === '__serenity_rec_banner') return;
                if (el.tagName === 'INPUT' && ['text','email','password','search'].includes(el.type)) return;
                window.__serenityRecQueue.push({
                  action: 'CLICK',
                  selector: bestLocator(el),
                  label: bestLabel(el),
                  tag: el.tagName.toLowerCase(),
                  value: '',
                  url: window.location.href
                });
              }, true);
              document.addEventListener('change', (e) => {
                const el = e.target;
                if (!el) return;
                const isPwd = el.type === 'password';
                const action = el.tagName === 'SELECT' ? 'SELECT' : 'TYPE';
                window.__serenityRecQueue.push({
                  action: action,
                  selector: bestLocator(el),
                  label: bestLabel(el),
                  tag: el.tagName.toLowerCase(),
                  value: isPwd ? 'secret_sauce' : String(el.value || '').slice(0, 60),
                  url: window.location.href
                });
              }, true);
            }
            const drained = (window.__serenityRecQueue || []).splice(0);
            return drained;
            """;

    private LiveRecorderMain() {
    }

    public static void main(String[] args) {
        if (args.length < 1 || args[0].isBlank()) {
            System.err.println("Usage: LiveRecorderMain <url>");
            System.exit(1);
        }
        String startUrl = args[0].trim();
        FirefoxOptions options = new FirefoxOptions();
        options.addArguments("--width=1280");
        options.addArguments("--height=840");

        WebDriver driver = null;
        try {
            driver = new FirefoxDriver(options);
            driver.manage().timeouts().pageLoadTimeout(Duration.ofSeconds(25));
            driver.get(startUrl);
            emit(Map.of(
                    "action", "NAVIGATE",
                    "selector", "",
                    "label", driver.getTitle() == null || driver.getTitle().isBlank() ? startUrl : driver.getTitle(),
                    "tag", "page",
                    "value", startUrl,
                    "url", driver.getCurrentUrl()
            ));

            String lastUrl = driver.getCurrentUrl();
            JavascriptExecutor js = (JavascriptExecutor) driver;
            while (!Thread.currentThread().isInterrupted()) {
                Thread.sleep(400);
                String currentUrl = driver.getCurrentUrl();
                if (currentUrl != null && !currentUrl.equals(lastUrl)) {
                    lastUrl = currentUrl;
                    emit(Map.of(
                            "action", "NAVIGATE",
                            "selector", "",
                            "label", "Navigated to " + currentUrl,
                            "tag", "page",
                            "value", currentUrl,
                            "url", currentUrl
                    ));
                }
                @SuppressWarnings("unchecked")
                List<Map<String, Object>> events = (List<Map<String, Object>>) js.executeScript(INJECT_SCRIPT);
                if (events != null) {
                    for (Map<String, Object> evt : events) {
                        emit(evt);
                    }
                }
            }
        } catch (WebDriverException closed) {
            System.out.println("REC_STATUS:BROWSER_CLOSED");
        } catch (InterruptedException ie) {
            Thread.currentThread().interrupt();
        } finally {
            if (driver != null) {
                try {
                    driver.quit();
                } catch (Exception ignored) {
                    // Browser already closed by user.
                }
            }
        }
    }

    private static void emit(Map<String, Object> event) {
        System.out.println("REC_EVENT:" + GSON.toJson(event));
        System.out.flush();
    }
}
