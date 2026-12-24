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

public final class BrowserSession {

    private static final ThreadLocal<WebDriver> DRIVER = new ThreadLocal<>();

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
        boolean headless = Boolean.parseBoolean(System.getProperty("headless.mode", "true"));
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
        created.manage().timeouts().implicitlyWait(Duration.ofSeconds(8));
        applyViewport(created);
        DRIVER.set(created);
        return created;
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
            try {
                active.quit();
            } catch (RuntimeException ignored) {
                // Ignore quit errors on teardown
            }
        }
    }
}
