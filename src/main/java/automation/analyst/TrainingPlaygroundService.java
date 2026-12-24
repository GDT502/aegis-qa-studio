package automation.analyst;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;

public final class TrainingPlaygroundService {

    private volatile boolean brokenButtonId;
    private volatile boolean wrongCartMath;
    private volatile boolean missingImageAlt;
    private volatile boolean slowApiDelay;
    private volatile boolean apiCheckout500;
    private final Set<String> completedMissions = ConcurrentHashMap.newKeySet();
    private final Map<String, AtomicInteger> flakyAttemptCounters = new ConcurrentHashMap<>();

    public record BugToggles(
            boolean brokenButtonId,
            boolean wrongCartMath,
            boolean missingImageAlt,
            boolean slowApiDelay,
            boolean apiCheckout500) {
    }

    public record TrainingMission(
            String id,
            String level,
            String title,
            String goal,
            String recommendedEngine,
            String bugHint,
            String acceptanceCriteria,
            boolean completed) {
    }

    public record PlaygroundState(
            String practiceAppUrl,
            String practiceApiBase,
            BugToggles bugs,
            int completedCount,
            int totalMissions,
            List<TrainingMission> missions) {
    }

    public PlaygroundState state(String originBaseUrl) {
        String base = (originBaseUrl == null || originBaseUrl.isBlank())
                ? "http://localhost:8080" : originBaseUrl.trim().replaceAll("/+$", "");
        List<TrainingMission> missions = buildMissions(base);
        int done = (int) missions.stream().filter(TrainingMission::completed).count();
        return new PlaygroundState(
                base + "/playground",
                base + "/api/playground",
                new BugToggles(brokenButtonId, wrongCartMath, missingImageAlt, slowApiDelay, apiCheckout500),
                done,
                missions.size(),
                missions
        );
    }

    public PlaygroundState updateBugs(
            Boolean brokenButton,
            Boolean wrongMath,
            Boolean missingAlt,
            Boolean slowApi,
            Boolean checkout500,
            String originBaseUrl) {
        if (brokenButton != null) {
            this.brokenButtonId = brokenButton;
        }
        if (wrongMath != null) {
            this.wrongCartMath = wrongMath;
        }
        if (missingAlt != null) {
            this.missingImageAlt = missingAlt;
        }
        if (slowApi != null) {
            this.slowApiDelay = slowApi;
        }
        if (checkout500 != null) {
            this.apiCheckout500 = checkout500;
        }
        return state(originBaseUrl);
    }

    public PlaygroundState toggleMission(String missionId, boolean completed, String originBaseUrl) {
        if (missionId != null && !missionId.isBlank()) {
            if (completed) {
                completedMissions.add(missionId.trim());
            } else {
                completedMissions.remove(missionId.trim());
            }
        }
        return state(originBaseUrl);
    }

    public PlaygroundState resetAll(String originBaseUrl) {
        this.brokenButtonId = false;
        this.wrongCartMath = false;
        this.missingImageAlt = false;
        this.slowApiDelay = false;
        this.apiCheckout500 = false;
        this.completedMissions.clear();
        this.flakyAttemptCounters.clear();
        return state(originBaseUrl);
    }

    /** Alternates fail (odd attempts: 1, 3, 5...) and pass (even attempts: 2, 4, 6...) per case ID. */
    public boolean nextFlakyAttemptShouldFail(String caseId) {
        String key = (caseId == null || caseId.isBlank()) ? "default" : caseId.trim().toLowerCase(Locale.ROOT);
        int attempt = flakyAttemptCounters.computeIfAbsent(key, k -> new AtomicInteger(0)).incrementAndGet();
        return (attempt % 2) == 1;
    }

    public boolean isSlowApiDelay() {
        return slowApiDelay;
    }

    public boolean isApiCheckout500() {
        return apiCheckout500;
    }

    public List<Map<String, Object>> productsCatalog() {
        return List.of(
                Map.of("id", 1, "name", "Aegis Mechanical Keyboard", "category", "Electronics",
                        "price", 99.00, "inStock", true),
                Map.of("id", 2, "name", "QA Automation Handbook", "category", "Books",
                        "price", 35.00, "inStock", true),
                Map.of("id", 3, "name", "Noise-Canceling Headset", "category", "Electronics",
                        "price", 149.00, "inStock", true),
                Map.of("id", 4, "name", "USB-C Travel Dock", "category", "Gear",
                        "price", 49.00, "inStock", true)
        );
    }

    public Map<String, Object> findProductById(int id) {
        for (Map<String, Object> p : productsCatalog()) {
            if (((Integer) p.get("id")) == id) {
                return p;
            }
        }
        return null;
    }

    public String renderPracticeAppHtml() {
        String signInDataTest = brokenButtonId ? "legacy-auth-btn-v2" : "sign-in";
        String signInId = brokenButtonId ? "legacy-sign-in-v2" : "sign-in-btn";
        int mathOvercharge = wrongCartMath ? 900 : 0;
        String altAttr = missingImageAlt ? "" : "alt=\"Aegis Training Product\"";
        String activeBugsBanner = (brokenButtonId || wrongCartMath || missingImageAlt
                || slowApiDelay || apiCheckout500)
                ? "<div class=\"bug-banner\">Training Bug Mode Active: "
                        + activeBugLabels() + "</div>"
                : "";

        return """
                <!DOCTYPE html>
                <html lang="en">
                <head>
                <meta charset="UTF-8">
                <title>Aegis Training Store — QA Playground</title>
                <style>
                  body{font-family:system-ui,-apple-system,sans-serif;margin:0;background:#0f172a;color:#e2e8f0;}
                  .top{display:flex;justify-content:space-between;align-items:center;padding:14px 22px;
                    background:#1e293b;border-bottom:1px solid #334155;}
                  .top strong{font-size:17px;}
                  .bug-banner{background:#7c2d12;color:#fed7aa;padding:8px 22px;font-size:12px;font-weight:700;}
                  .wrap{max-width:860px;margin:22px auto;padding:0 18px;}
                  .card{background:#1e293b;border:1px solid #334155;border-radius:12px;padding:20px;margin-bottom:16px;}
                  .row{display:flex;gap:10px;flex-wrap:wrap;align-items:end;}
                  label{display:block;font-size:12px;color:#94a3b8;margin-bottom:4px;}
                  input,select{padding:8px 10px;border-radius:8px;border:1px solid #475569;
                    background:#0f172a;color:#f8fafc;font-size:13px;}
                  button{padding:8px 14px;border-radius:8px;border:none;background:#4f46e5;color:#fff;
                    font-weight:700;cursor:pointer;font-size:13px;}
                  button.secondary{background:#334155;}
                  button.success{background:#16a34a;}
                  .err{color:#fca5a5;margin-top:8px;font-size:13px;font-weight:600;}
                  .ok{color:#86efac;margin-top:8px;font-size:14px;font-weight:700;}
                  .grid{display:grid;grid-template-columns:repeat(auto-fit,minmax(190px,1fr));gap:12px;margin-top:12px;}
                  .prod{background:#0f172a;border:1px solid #334155;border-radius:10px;padding:12px;}
                  .prod img{width:100%;height:56px;object-fit:cover;border-radius:6px;background:#1e293b;
                    margin-bottom:8px;}
                  .hidden{display:none;}
                </style>
                </head>
                <body>
                  <div class="top">
                    <strong>Aegis Training Store (Offline QA Sandbox)</strong>
                    <span id="cart-badge">Cart: 0</span>
                  </div>
                  {{BUG_BANNER}}
                  <div class="wrap">
                    <div id="login-card" class="card">
                      <h2 style="margin:0 0 8px;">Trainee Sign In</h2>
                      <p style="margin:0 0 12px;color:#94a3b8;font-size:13px;">
                        Credentials: <code>trainee</code> / <code>practice123</code>
                      </p>
                      <div class="row">
                        <div>
                          <label for="username">Username</label>
                          <input id="username" name="username" placeholder="Username" />
                        </div>
                        <div>
                          <label for="password">Password</label>
                          <input id="password" name="password" type="password" placeholder="Password" />
                        </div>
                        <button id="{{SIGNIN_ID}}" data-test="{{SIGNIN_TEST}}" onclick="doLogin()">Sign In</button>
                      </div>
                      <div id="login-msg" class="err"></div>
                    </div>

                    <div id="shop-card" class="card hidden">
                      <div style="display:flex;justify-content:space-between;align-items:center;
                        flex-wrap:wrap;gap:8px;">
                        <h2 id="welcome-heading" style="margin:0;">Welcome, trainee</h2>
                        <div class="row">
                          <select id="category" aria-label="Category" onchange="renderCatalog()">
                            <option value="All">All Categories</option>
                            <option value="Electronics">Electronics</option>
                            <option value="Books">Books</option>
                            <option value="Gear">Gear</option>
                          </select>
                          <button id="sign-out-btn" data-test="sign-out-btn"
                            class="secondary" onclick="doLogout()">Sign Out</button>
                        </div>
                      </div>
                      <div id="catalog-grid" class="grid"></div>
                      <div style="margin-top:16px;padding-top:12px;border-top:1px solid #334155;
                        display:flex;justify-content:space-between;align-items:center;flex-wrap:wrap;gap:10px;">
                        <div id="cart-summary">Cart Total: $0.00</div>
                        <button id="checkout-btn" data-test="checkout-btn"
                          class="success" onclick="doCheckout()">Checkout</button>
                      </div>
                      <div id="order-msg" class="ok"></div>
                    </div>
                  </div>
                <script>
                  const OVERCHARGE = {{OVERCHARGE}};
                  const PRODUCTS = [
                    { id: 1, name: 'Aegis Mechanical Keyboard', category: 'Electronics', price: 99 },
                    { id: 2, name: 'QA Automation Handbook', category: 'Books', price: 35 },
                    { id: 3, name: 'Noise-Canceling Headset', category: 'Electronics', price: 149 },
                    { id: 4, name: 'USB-C Travel Dock', category: 'Gear', price: 49 }
                  ];
                  let cart = [];
                  function doLogin() {
                    const u = document.getElementById('username').value.trim();
                    const p = document.getElementById('password').value;
                    if (u === 'trainee' && p === 'practice123') {
                      document.getElementById('login-msg').textContent = '';
                      document.getElementById('login-card').classList.add('hidden');
                      document.getElementById('shop-card').classList.remove('hidden');
                      renderCatalog();
                    } else {
                      document.getElementById('login-msg').textContent = 'Invalid trainee credentials';
                    }
                  }
                  function doLogout() {
                    cart = [];
                    updateCartUi();
                    document.getElementById('order-msg').textContent = '';
                    document.getElementById('shop-card').classList.add('hidden');
                    document.getElementById('login-card').classList.remove('hidden');
                  }
                  function renderCatalog() {
                    const cat = document.getElementById('category').value;
                    const items = cat === 'All' ? PRODUCTS : PRODUCTS.filter(p => p.category === cat);
                    const svg = "data:image/svg+xml;utf8,"
                      + "<svg xmlns='http://www.w3.org/2000/svg' width='200' height='60'>"
                      + "<rect width='200' height='60' fill='%23334155'/></svg>";
                    document.getElementById('catalog-grid').innerHTML = items.map(p =>
                      '<div class="prod"><img src="' + svg + '" {{ALT_ATTR}} />'
                      + '<div><strong>' + p.name + '</strong></div>'
                      + '<div style="color:#94a3b8;font-size:12px;margin:4px 0 8px;">'
                      + p.category + ' &bull; $' + p.price.toFixed(2) + '</div>'
                      + '<button id="add-product-' + p.id + '" data-test="add-product-' + p.id
                      + '" onclick="addCart(' + p.id + ')">Add ' + p.name + '</button></div>'
                    ).join('');
                  }
                  function addCart(id) {
                    const item = PRODUCTS.find(p => p.id === id);
                    if (item) { cart.push(item); updateCartUi(); }
                  }
                  function updateCartUi() {
                    const sub = cart.reduce((s, i) => s + i.price, 0);
                    const tot = cart.length ? sub + OVERCHARGE : 0;
                    document.getElementById('cart-badge').textContent = 'Cart: ' + cart.length;
                    document.getElementById('cart-summary').textContent = 'Cart Total: $' + tot.toFixed(2);
                  }
                  function doCheckout() {
                    const sub = cart.reduce((s, i) => s + i.price, 0);
                    const tot = cart.length ? sub + OVERCHARGE : 0;
                    const params = new URLSearchParams(window.location.search);
                    const fault = (params.get('fault') || '').toLowerCase();
                    const caseId = params.get('case') || 'default';
                    const msgEl = document.getElementById('order-msg');
                    if (fault === 'jserror') {
                      msgEl.className = 'err';
                      msgEl.setAttribute('role', 'alert');
                      msgEl.setAttribute('data-test', 'error');
                      msgEl.textContent = 'Client rendering error during checkout calculation';
                      setTimeout(() => {
                        throw new TypeError("Cannot read properties of undefined (reading 'calculateOrderTotal')");
                      }, 0);
                      return;
                    }
                    if (fault === 'api500' || fault === 'auth401' || fault === 'flaky' || fault === 'slow') {
                      msgEl.textContent = 'Processing order...';
                      const url = '/api/playground/orders?fault=' + encodeURIComponent(fault)
                        + '&case=' + encodeURIComponent(caseId);
                      fetch(url, { method: 'POST', headers: { 'Content-Type': 'application/json' }, body: '{}' })
                        .then(async (resp) => {
                          if (!resp.ok) {
                            const detail = resp.status === 401
                              ? 'Session expired — please sign in again (HTTP 401)'
                              : 'Checkout failed: Payment gateway returned HTTP ' + resp.status;
                            console.error('Checkout request failed (' + resp.status + '): ' + detail);
                            msgEl.className = 'err';
                            msgEl.setAttribute('role', 'alert');
                            msgEl.setAttribute('data-test', 'error');
                            msgEl.textContent = detail;
                            return;
                          }
                          msgEl.className = 'ok';
                          msgEl.removeAttribute('role');
                          msgEl.removeAttribute('data-test');
                          msgEl.textContent = 'Order Confirmed — Total: $' + tot.toFixed(2);
                        })
                        .catch((err) => {
                          console.error('Checkout network exception: ' + err);
                          msgEl.className = 'err';
                          msgEl.setAttribute('role', 'alert');
                          msgEl.setAttribute('data-test', 'error');
                          msgEl.textContent = 'Network failure contacting checkout API';
                        });
                      return;
                    }
                    msgEl.className = 'ok';
                    msgEl.textContent = 'Order Confirmed — Total: $' + tot.toFixed(2);
                  }
                </script>
                </body>
                </html>
                """
                .replace("{{BUG_BANNER}}", activeBugsBanner)
                .replace("{{SIGNIN_ID}}", signInId)
                .replace("{{SIGNIN_TEST}}", signInDataTest)
                .replace("{{OVERCHARGE}}", String.valueOf(mathOvercharge))
                .replace("{{ALT_ATTR}}", altAttr);
    }

    public static Map<String, String> translateSampleStep(String rawStep) {
        String step = (rawStep == null || rawStep.isBlank())
                ? "When I enter \"trainee\" into \"Username\"" : rawStep.trim();
        String low = step.toLowerCase(Locale.ROOT);
        List<String> q = new java.util.ArrayList<>();
        java.util.regex.Matcher m = java.util.regex.Pattern.compile("\"([^\"]*)\"").matcher(step);
        while (m.find()) {
            q.add(m.group(1));
        }

        String pw;
        String cy;
        String py;
        String javaCode;

        if ((low.contains("get ") || low.contains("post ")) && !q.isEmpty()) {
            String path = q.get(0);
            pw = "const res = await request.get(BASE + '" + path + "');\nexpect(res.status()).toBe(200);";
            cy = "cy.request(BASE + '" + path + "').its('status').should('eq', 200);";
            py = "r = urllib.request.urlopen(BASE + '" + path + "')\nassert r.status == 200";
            javaCode = "HttpResponse<String> res = http.send(req, BodyHandlers.ofString());\n"
                    + "assertEquals(200, res.statusCode());";
        } else if ((low.contains("open") || low.contains("visit")) && !q.isEmpty()) {
            String url = q.get(0);
            pw = "await page.goto('" + url + "');";
            cy = "cy.visit('" + url + "');";
            py = "page.goto(\"" + url + "\")";
            javaCode = "driver.get(\"" + url + "\");";
        } else if ((low.contains("enter") || low.contains("type")) && q.size() >= 2) {
            String val = q.get(0);
            String field = q.get(1);
            pw = "await page.getByLabel('" + field + "').fill('" + val + "');";
            cy = "cy.get('[placeholder=\"" + field + "\"]').clear().type('" + val + "');";
            py = "page.get_by_label(\"" + field + "\").fill(\"" + val + "\")";
            javaCode = "driver.findElement(By.name(\"" + field.toLowerCase(Locale.ROOT)
                    + "\")).sendKeys(\"" + val + "\");";
        } else if ((low.contains("select") || low.contains("choose")) && q.size() >= 2) {
            String opt = q.get(0);
            String field = q.get(1);
            pw = "await page.getByLabel('" + field + "').selectOption({ label: '" + opt + "' });";
            cy = "cy.get('select[aria-label=\"" + field + "\"]').select('" + opt + "');";
            py = "page.get_by_label(\"" + field + "\").select_option(label=\"" + opt + "\")";
            javaCode = "new Select(driver.findElement(By.id(\"" + field.toLowerCase(Locale.ROOT)
                    + "\"))).selectByVisibleText(\"" + opt + "\");";
        } else if ((low.contains("click") || low.contains("press")) && !q.isEmpty()) {
            String btn = q.get(0);
            pw = "await page.getByRole('button', { name: '" + btn + "' }).click();";
            cy = "cy.contains('button', '" + btn + "').click();";
            py = "page.get_by_role('button', name=\"" + btn + "\").click()";
            javaCode = "driver.findElement(By.xpath(\"//button[contains(.,'" + btn + "')]\")).click();";
        } else if (low.contains("url") && !q.isEmpty()) {
            String frag = q.get(0);
            pw = "expect(page.url()).toContain('" + frag + "');";
            cy = "cy.url().should('include', '" + frag + "');";
            py = "assert \"" + frag + "\" in page.url";
            javaCode = "assertTrue(driver.getCurrentUrl().contains(\"" + frag + "\"));";
        } else if (!q.isEmpty()) {
            String txt = q.get(0);
            pw = "await expect(page.getByText('" + txt + "')).toBeVisible();";
            cy = "cy.contains('" + txt + "').should('be.visible');";
            py = "expect(page.get_by_text(\"" + txt + "\")).to_be_visible()";
            javaCode = "assertTrue(driver.getPageSource().contains(\"" + txt + "\"));";
        } else {
            pw = "// Tip: include quoted values, e.g. When I click \"Sign In\"";
            cy = "// Tip: include quoted values, e.g. When I click \"Sign In\"";
            py = "# Tip: include quoted values, e.g. When I click \"Sign In\"";
            javaCode = "// Tip: include quoted values, e.g. When I click \"Sign In\"";
        }

        Map<String, String> out = new LinkedHashMap<>();
        out.put("playwrightTs", pw);
        out.put("cypressJs", cy);
        out.put("pytestPy", py);
        out.put("javaBdd", javaCode);
        return out;
    }

    private List<TrainingMission> buildMissions(String base) {
        String pgUrl = base + "/playground";
        return List.of(
                new TrainingMission(
                        "M1", "Beginner",
                        "Mission 1: Your First Automated Login",
                        "Sign into the local Training Store and verify the welcome dashboard renders.",
                        "playwright-ts",
                        "Runs 100% offline against " + pgUrl,
                        "1. Trainee signs in successfully\n"
                                + "* Given I open \"" + pgUrl + "\"\n"
                                + "* When I enter \"trainee\" into \"Username\"\n"
                                + "* And I enter \"practice123\" into \"Password\"\n"
                                + "* And I click \"Sign In\"\n"
                                + "* Then I should see \"Welcome, trainee\"",
                        completedMissions.contains("M1")
                ),
                new TrainingMission(
                        "M2", "Beginner",
                        "Mission 2: Negative Login Error Verification",
                        "Confirm invalid credentials are blocked with a clear error message.",
                        "cypress-js",
                        "Great starter negative test with Filmstrip screenshots",
                        "1. Invalid trainee password is rejected\n"
                                + "* Given I open \"" + pgUrl + "\"\n"
                                + "* When I enter \"trainee\" into \"Username\"\n"
                                + "* And I enter \"wrongpass\" into \"Password\"\n"
                                + "* And I click \"Sign In\"\n"
                                + "* Then I should see \"Invalid trainee credentials\"",
                        completedMissions.contains("M2")
                ),
                new TrainingMission(
                        "M3", "Intermediate",
                        "Mission 3: Catch an Injected Checkout Math Bug",
                        "Add the Mechanical Keyboard to cart & checkout. Toggle Bug #2 ON to watch your test fail!",
                        "playwright-ts",
                        "Toggle 'Wrong Cart Math' ON to practice catching a $900 overcharge bug",
                        "1. Add keyboard and verify exact checkout total\n"
                                + "* Given I open \"" + pgUrl + "\"\n"
                                + "* When I enter \"trainee\" into \"Username\"\n"
                                + "* And I enter \"practice123\" into \"Password\"\n"
                                + "* And I click \"Sign In\"\n"
                                + "* And I click \"Add Aegis Mechanical Keyboard\"\n"
                                + "* And I click \"Checkout\"\n"
                                + "* Then I should see \"Order Confirmed — Total: $99.00\"",
                        completedMissions.contains("M3")
                ),
                new TrainingMission(
                        "M4", "Intermediate",
                        "Mission 4: Local REST API 200 & 404 Contracts",
                        "Verify the local /api/playground/products catalog (200) and missing ID (404).",
                        "karate-api",
                        "Runs in < 1 second using Karate API DSL",
                        "1. Fetch playground products returns HTTP 200\n"
                                + "* When the API client sends a GET request to \"" + base
                                + "/api/playground/products\"\n"
                                + "* Then the API should respond with HTTP 200 within 1000 ms\n"
                                + "* And the response should contain \"Aegis Mechanical Keyboard\"\n\n"
                                + "2. Unknown product ID returns HTTP 404\n"
                                + "* When the API client sends a GET request to \"" + base
                                + "/api/playground/products/999\"\n"
                                + "* Then the API should respond with HTTP 404 within 1000 ms",
                        completedMissions.contains("M4")
                ),
                new TrainingMission(
                        "M5", "Advanced",
                        "Mission 5: Resilient Locators Under UI Drift",
                        "Toggle Bug #1 ('Renamed Button ID') ON, then run login across Playwright, Cypress & Pytest.",
                        "pytest-playwright",
                        "Proves smartClick survives renamed data-test & button IDs",
                        "1. Login survives renamed Sign In button ID\n"
                                + "* Given I open \"" + pgUrl + "\"\n"
                                + "* When I enter \"trainee\" into \"Username\"\n"
                                + "* And I enter \"practice123\" into \"Password\"\n"
                                + "* And I click \"Sign In\"\n"
                                + "* And I select \"Books\" from \"Category\"\n"
                                + "* Then I should see \"QA Automation Handbook\"",
                        completedMissions.contains("M5")
                ),
                new TrainingMission(
                        "M6", "Advanced",
                        "Mission 6: Catch an API SLA Latency Regression",
                        "Toggle Bug #4 ('1.8s API Delay') ON and watch the < 1000 ms SLA assertion fail the build!",
                        "karate-api",
                        "Toggle '1.8s API Latency Spike' ON then OFF to compare pass vs fail",
                        "1. Products endpoint stays within 1000 ms SLA\n"
                                + "* When the API client sends a GET request to \"" + base
                                + "/api/playground/products\"\n"
                                + "* Then the API should respond with HTTP 200 within 1000 ms",
                        completedMissions.contains("M6")
                )
        );
    }

    private String activeBugLabels() {
        List<String> labels = new java.util.ArrayList<>();
        if (brokenButtonId) {
            labels.add("Renamed Button ID");
        }
        if (wrongCartMath) {
            labels.add("Wrong Cart Math (+$900)");
        }
        if (missingImageAlt) {
            labels.add("Missing Image Alt (WCAG)");
        }
        if (slowApiDelay) {
            labels.add("1.8s API Latency Spike");
        }
        if (apiCheckout500) {
            labels.add("Checkout API 500 Fault");
        }
        return String.join(" • ", labels);
    }
}
