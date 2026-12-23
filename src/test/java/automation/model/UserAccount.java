package automation.model;

import java.util.Locale;

public enum UserAccount {
    STANDARD_USER("standard_user"),
    LOCKED_OUT_USER("locked_out_user"),
    PROBLEM_USER("problem_user"),
    PERFORMANCE_GLITCH_USER("performance_glitch_user");

    private static final String DEFAULT_DEMO_PASSWORD = "secret_sauce";
    private static final String PASSWORD_ENV_VAR = "SAUCEDEMO_PASSWORD";
    private static final String PASSWORD_SYS_PROP = "saucedemo.password";

    private final String username;

    UserAccount(String username) {
        this.username = username;
    }

    public String username() {
        return username;
    }

    public String password() {
        String configured = System.getProperty(PASSWORD_SYS_PROP);
        if (configured != null && !configured.isBlank()) {
            return configured;
        }
        String fromEnv = System.getenv(PASSWORD_ENV_VAR);
        if (fromEnv != null && !fromEnv.isBlank()) {
            return fromEnv;
        }
        return DEFAULT_DEMO_PASSWORD;
    }

    public static UserAccount fromDescription(String description) {
        if (description == null || description.isBlank()) {
            throw new IllegalArgumentException("User account description must not be blank");
        }
        String normalized = description.trim().toLowerCase(Locale.ROOT);
        if (normalized.contains("standard")) {
            return STANDARD_USER;
        }
        if (normalized.contains("locked")) {
            return LOCKED_OUT_USER;
        }
        if (normalized.contains("problem")) {
            return PROBLEM_USER;
        }
        if (normalized.contains("performance")) {
            return PERFORMANCE_GLITCH_USER;
        }
        throw new IllegalArgumentException("Unknown user account description: " + description);
    }
}
