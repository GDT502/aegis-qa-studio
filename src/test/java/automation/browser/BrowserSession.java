package automation.browser;

import org.openqa.selenium.Dimension;
import org.openqa.selenium.WebDriver;
import org.openqa.selenium.chrome.ChromeDriver;
import org.openqa.selenium.chrome.ChromeOptions;
import org.openqa.selenium.edge.EdgeDriver;
import org.openqa.selenium.edge.EdgeOptions;
import org.openqa.selenium.firefox.FirefoxDriver;
import org.openqa.selenium.firefox.FirefoxOptions;

import java.time.Duration;
import java.util.Locale;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

public final class BrowserSession {

    private static final ThreadLocal<WebDriver> DRIVER = new ThreadLocal<>();
    private static final Set<WebDriver> ACTIVE_DRIVERS = ConcurrentHashMap.newKeySet();

    static {
        Runtime.getRuntime().addShutdownHook(new Thread(() -> {
            for (WebDriver d : ACTIVE_DRIVERS) {
                try {
                    d.quit();
                } catch (RuntimeException ignored) {
                    // Best-effort driver teardown on JVM exit
                }
            }
            ACTIVE_DRIVERS.clear();
        }, "aegis-webdriver-shutdown"));
    }

    private BrowserSession() {
    }

    public static boolean isOpen() {
        return DRIVER.get() != null;
    }

    public static WebDriver currentDriver() {
        return DRIVER.get();
    }

    public static WebDriver getOrCreate() {
        WebDriver existing = DRIVER.get();
        if (existing != null) {
            return existing;
        }
        String browser = System.getProperty("environment",
                System.getProperty("aegis.browser", "firefox")).trim().toLowerCase(Locale.ROOT);
        String headlessDefault = System.getenv("HEADLESS");
        boolean headless = Boolean.parseBoolean(System.getProperty(
                "headless.mode",
                (headlessDefault == null || headlessDefault.isBlank()) ? "true" : headlessDefault));
        WebDriver created = switch (browser) {
            case "chrome", "chromium" -> {
                ChromeOptions opts = new ChromeOptions();
                if (headless) {
                    opts.addArguments("--headless=new");
                }
                opts.addArguments("--window-size=1440,900", "--no-sandbox");
                yield new ChromeDriver(opts);
            }
            case "edge" -> {
                EdgeOptions opts = new EdgeOptions();
                if (headless) {
                    opts.addArguments("--headless=new");
                }
                yield new EdgeDriver(opts);
            }
            default -> {
                FirefoxOptions opts = new FirefoxOptions();
                if (headless) {
                    opts.addArguments("-headless");
                }
                opts.addArguments("--width=1440", "--height=900");
                yield new FirefoxDriver(opts);
            }
        };
        try {
            created.manage().timeouts().implicitlyWait(Duration.ofSeconds(2));
            created.manage().timeouts().pageLoadTimeout(Duration.ofSeconds(30));
            applyViewport(created);
            ACTIVE_DRIVERS.add(created);
            DRIVER.set(created);
            return created;
        } catch (RuntimeException ex) {
            try {
                created.quit();
            } catch (RuntimeException ignored) {
                // Ignore cleanup failure
            }
            throw ex;
        }
    }

    public static void applyViewport(WebDriver driver) {
        if (driver == null) {
            return;
        }
        String viewport = System.getProperty("test.viewport", "desktop").trim().toLowerCase(Locale.ROOT);
        Dimension target = switch (viewport) {
            case "mobile" -> new Dimension(390, 844);
            case "tablet" -> new Dimension(768, 1024);
            default -> new Dimension(1440, 900);
        };
        try {
            driver.manage().window().setSize(target);
        } catch (RuntimeException ignored) {
            // Driver may not support resizing
        }
    }

    public static void close() {
        WebDriver active = DRIVER.get();
        DRIVER.remove();
        if (active != null) {
            ACTIVE_DRIVERS.remove(active);
            try {
                active.quit();
            } catch (RuntimeException ignored) {
                // Ignore quit errors on teardown
            }
        }
    }
}
