package automation.healing;

import org.openqa.selenium.JavascriptExecutor;
import org.openqa.selenium.WebDriver;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

public final class DomInspector {

    private static final String EXTRACT_INTERACTIVE_ELEMENTS_JS = """
            const selector = "button, input, a, select, textarea, [role='button'], [data-test]";
            const elements = Array.from(document.querySelectorAll(selector));
            const visible = elements.filter(el => {
              const style = window.getComputedStyle(el);
              if (style.display === 'none' || style.visibility === 'hidden') return false;
              const rect = el.getBoundingClientRect();
              return rect.width > 0 && rect.height > 0;
            });

            function buildSelector(el) {
              const dt = el.getAttribute('data-test');
              if (dt) {
                const dtSel = `[data-test="${CSS.escape(dt)}"]`;
                if (document.querySelectorAll(dtSel).length === 1) {
                  return dtSel;
                }
              }
              if (el.id) {
                const idSel = `#${CSS.escape(el.id)}`;
                if (document.querySelectorAll(idSel).length === 1) {
                  return idSel;
                }
              }
              const name = el.getAttribute('name');
              const tag = el.tagName.toLowerCase();
              if (name) {
                const nameSel = `${tag}[name="${CSS.escape(name)}"]`;
                if (document.querySelectorAll(nameSel).length === 1) {
                  return nameSel;
                }
              }
              return '';
            }

            return visible.slice(0, 60).map(el => ({
              tag: el.tagName.toLowerCase(),
              id: el.id || '',
              name: el.getAttribute('name') || '',
              dataTest: el.getAttribute('data-test') || '',
              ariaLabel: el.getAttribute('aria-label') || '',
              placeholder: el.getAttribute('placeholder') || '',
              type: el.getAttribute('type') || '',
              text: (el.innerText || el.value || '').trim().slice(0, 80),
              cssSelector: buildSelector(el)
            })).filter(item => item.cssSelector.length > 0);
            """;

    private DomInspector() {
    }

    public static boolean isDocumentReady(WebDriver driver) {
        if (!(driver instanceof JavascriptExecutor js)) {
            return true;
        }
        try {
            Object state = js.executeScript("return document.readyState");
            return "complete".equals(state);
        } catch (RuntimeException e) {
            return false;
        }
    }

    @SuppressWarnings("unchecked")
    public static List<DomCandidate> extractCandidates(WebDriver driver) {
        if (!(driver instanceof JavascriptExecutor js)) {
            return List.of();
        }
        Object rawResult = js.executeScript(EXTRACT_INTERACTIVE_ELEMENTS_JS);
        if (!(rawResult instanceof List<?> rows)) {
            return List.of();
        }

        List<DomCandidate> candidates = new ArrayList<>();
        for (Object row : rows) {
            if (row instanceof Map<?, ?> map) {
                Map<String, Object> attrs = (Map<String, Object>) map;
                candidates.add(new DomCandidate(
                        stringVal(attrs.get("tag")),
                        stringVal(attrs.get("id")),
                        stringVal(attrs.get("name")),
                        stringVal(attrs.get("dataTest")),
                        stringVal(attrs.get("ariaLabel")),
                        stringVal(attrs.get("placeholder")),
                        stringVal(attrs.get("type")),
                        stringVal(attrs.get("text")),
                        stringVal(attrs.get("cssSelector"))
                ));
            }
        }
        return candidates;
    }

    private static String stringVal(Object value) {
        return value == null ? "" : value.toString().trim();
    }
}
