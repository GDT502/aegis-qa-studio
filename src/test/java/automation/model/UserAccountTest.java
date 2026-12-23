package automation.model;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.NullAndEmptySource;
import org.junit.jupiter.params.provider.ValueSource;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

class UserAccountTest {

    private static final String PASSWORD_PROPERTY = "saucedemo.password";

    @AfterEach
    void clearPasswordOverride() {
        System.clearProperty(PASSWORD_PROPERTY);
    }

    @ParameterizedTest
    @CsvSource({
            "a standard user, STANDARD_USER",
            "Standard, STANDARD_USER",
            "a locked-out user, LOCKED_OUT_USER",
            "problem user, PROBLEM_USER",
            "a performance glitch user, PERFORMANCE_GLITCH_USER"
    })
    void resolvesAccountFromDescription(String description, UserAccount expected) {
        assertEquals(expected, UserAccount.fromDescription(description));
    }

    @ParameterizedTest
    @NullAndEmptySource
    @ValueSource(strings = {"   ", "admin user", "guest"})
    void rejectsUnknownOrBlankDescriptions(String description) {
        assertThrows(IllegalArgumentException.class, () -> UserAccount.fromDescription(description));
    }

    @Test
    void respectsPasswordSystemPropertyOverride() {
        System.setProperty(PASSWORD_PROPERTY, "custom_override");
        assertEquals("custom_override", UserAccount.STANDARD_USER.password());
    }
}
