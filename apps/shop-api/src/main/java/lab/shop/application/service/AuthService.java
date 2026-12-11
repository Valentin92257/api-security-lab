package lab.shop.application.service;

import jakarta.validation.Validator;
import jakarta.validation.constraints.Email;
import jakarta.validation.constraints.Size;
import lab.contracts.shop.model.LoginRequest;
import lab.contracts.shop.model.LoginResult;
import lab.contracts.shop.model.RegisterRequest;
import lab.contracts.shop.model.User;
import lab.shop.api.exception.BadRequestException;
import lab.shop.api.exception.ConflictException;
import lab.shop.api.exception.UnauthorizedException;
import lab.shop.api.security.JwtProperties;
import lab.shop.api.security.JwtService;
import lab.shop.application.BusinessClock;
import lab.shop.application.model.UserCredentials;
import lab.shop.application.repository.CartRepository;
import lab.shop.application.repository.UserRepository;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.nio.charset.StandardCharsets;
import java.util.Locale;
import java.util.Optional;
import java.util.UUID;
import java.util.regex.Pattern;

@Service
public class AuthService {

    private static final Pattern LOGIN_PATTERN = Pattern.compile("[a-z0-9_]{3,32}");
    private static final int NAME_MAX_LENGTH = 100;
    private static final int EMAIL_MAX_LENGTH = 254;
    private static final int PASSWORD_MIN_BYTES = 8;
    private static final int PASSWORD_MAX_BYTES = 72;

    private final UserRepository userRepository;
    private final CartRepository cartRepository;
    private final PasswordEncoder passwordEncoder;
    private final JwtService jwtService;
    private final JwtProperties jwtProperties;
    private final BusinessClock businessClock;
    private final LoginAttemptLimiter loginAttemptLimiter;
    private final Validator validator;

    /**
     * Хеш-пустышка: пароль проверяется и для несуществующего логина, чтобы время ответа не выдавало его.
     */
    private final String dummyHash;

    public AuthService(UserRepository userRepository,
                       CartRepository cartRepository,
                       PasswordEncoder passwordEncoder,
                       JwtService jwtService,
                       JwtProperties jwtProperties,
                       BusinessClock businessClock,
                       LoginAttemptLimiter loginAttemptLimiter,
                       Validator validator) {
        this.userRepository = userRepository;
        this.cartRepository = cartRepository;
        this.passwordEncoder = passwordEncoder;
        this.jwtService = jwtService;
        this.jwtProperties = jwtProperties;
        this.businessClock = businessClock;
        this.loginAttemptLimiter = loginAttemptLimiter;
        this.validator = validator;
        this.dummyHash = passwordEncoder.encode("dummy-password");
    }

    @Transactional
    public User register(RegisterRequest request) {
        String login = normalizeLogin(request.getLogin());
        String name = normalizeName(request.getName());
        String email = normalizeEmail(request.getEmail());
        validatePassword(request.getPassword());

        String hash = passwordEncoder.encode(request.getPassword());
        try {
            long id = userRepository.insert(login, name, email, hash);
            cartRepository.createEmpty(id, businessClock.now());
            return new User(id, login, name, email);
        } catch (DuplicateKeyException e) {
            throw new ConflictException("Логин или email уже заняты", e);
        } catch (DataIntegrityViolationException e) {
            throw new BadRequestException("Неправильный формат данных", e);
        }
    }

    public LoginResult login(LoginRequest request, String clientIp, UUID requestId) {
        String login = normalizeLogin(request.getLogin());
        validatePassword(request.getPassword());

        try (LoginAttemptLimiter.AttemptPermit permit = loginAttemptLimiter.acquire(clientIp, login, requestId)) {
            Optional<UserCredentials> credentials = userRepository.findCredentialsByLogin(login);
            boolean matches = passwordEncoder.matches(
                    request.getPassword(),
                    credentials.map(UserCredentials::passwordHash).orElse(dummyHash));

            if (credentials.isEmpty() || !matches) {
                permit.recordFailure();
                throw new UnauthorizedException("Неверный логин или пароль");
            }
            permit.recordSuccess();
            return new LoginResult(
                    jwtService.issue(credentials.get().id()),
                    LoginResult.TokenTypeEnum.BEARER,
                    (int) jwtProperties.ttl().toSeconds());
        }
    }

    /**
     * trim и lowercase, затем [a-z0-9_]{3,32}.
     */
    private static String normalizeLogin(String raw) {
        String login = requireText(raw, "login").toLowerCase(Locale.ROOT);
        if (!LOGIN_PATTERN.matcher(login).matches()) {
            throw new BadRequestException("login не соответствует [a-z0-9_]{3,32}");
        }
        return login;
    }

    /**
     * 8-72 байта UTF-8, без нормализации.
     */
    private static void validatePassword(String password) {
        if (password == null) {
            throw new BadRequestException("password не указан");
        }
        int bytes = password.getBytes(StandardCharsets.UTF_8).length;
        if (bytes < PASSWORD_MIN_BYTES || bytes > PASSWORD_MAX_BYTES) {
            throw new BadRequestException("password должен занимать 8-72 байта UTF-8");
        }
    }

    private static String normalizeName(String raw) {
        String name = requireText(raw, "name");
        if (name.length() > NAME_MAX_LENGTH) {
            throw new BadRequestException("name должен быть не длиннее 100 символов");
        }
        return name;
    }

    private String normalizeEmail(String raw) {
        String email = requireText(raw, "email").toLowerCase(Locale.ROOT);
        if (!validator.validateValue(EmailCandidate.class, "value", email).isEmpty()) {
            throw new BadRequestException("Некорректный формат email");
        }
        return email;
    }

    private record EmailCandidate(
            @Email(regexp = ".+@.+\\..+")
            @Size(max = EMAIL_MAX_LENGTH)
            String value
    ) {
    }

    private static String requireText(String value, String field) {
        if (value == null || value.isBlank()) {
            throw new BadRequestException(field + " не указан");
        }
        return value.trim();
    }
}
