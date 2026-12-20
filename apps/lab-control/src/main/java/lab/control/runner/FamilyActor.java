package lab.control.runner;

import java.nio.charset.StandardCharsets;
import java.util.Objects;
import java.util.regex.Pattern;

/**
 * Актёр attacks-сценария: фикстурный пользователь семейства с собственным доступом.
 */
public record FamilyActor(long userId, String login, String password) {
    private static final Pattern LOGIN = Pattern.compile("[a-z0-9_]{3,32}");
    private static final long MAX_ID = 9007199254740991L;

    public FamilyActor {
        Objects.requireNonNull(login);
        Objects.requireNonNull(password);
        int passwordBytes = password.getBytes(StandardCharsets.UTF_8).length;
        if (userId < 1 || userId > MAX_ID || !LOGIN.matcher(login).matches()
                || passwordBytes < 8 || passwordBytes > 72) {
            throw new IllegalArgumentException("Invalid family actor");
        }
    }

    @Override
    public String toString() {
        return "FamilyActor[userId=" + userId + ", login=" + login + "]";
    }
}
