package automation.healing;

import org.openqa.selenium.By;

public record HealingResult(By locator, HealingStrategy strategy, double confidence, String reason) {
}
