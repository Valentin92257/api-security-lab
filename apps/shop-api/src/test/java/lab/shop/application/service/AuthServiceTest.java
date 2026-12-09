package lab.shop.application.service;

import jakarta.validation.Validation;
import jakarta.validation.Validator;
import jakarta.validation.ValidatorFactory;
import lab.contracts.shop.model.LoginRequest;
import lab.contracts.shop.model.LoginResult;
import lab.contracts.shop.model.RegisterRequest;
import lab.contracts.shop.model.User;
import lab.shop.api.exception.BadRequestException;
import lab.shop.api.exception.ConflictException;
import lab.shop.api.exception.RateLimitedException;
import lab.shop.api.exception.UnauthorizedException;
import lab.shop.api.security.JwtProperties;
import lab.shop.api.security.JwtService;
import lab.shop.application.BusinessClock;
import lab.shop.application.model.UserCredentials;
import lab.shop.application.repository.CartRepository;
import lab.shop.application.repository.UserRepository;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.security.crypto.password.PasswordEncoder;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
class AuthServiceTest {

    private static final String DUMMY_HASH = "dummy-hash-value";
    private static final String VALID_PASSWORD = "password123";

    @Mock
    private UserRepository userRepository;
    @Mock
    private CartRepository cartRepository;
    @Mock
    private PasswordEncoder passwordEncoder;
    @Mock
    private JwtService jwtService;
    @Mock
    private LoginAttemptLimiter loginAttemptLimiter;
    @Mock
    private LoginAttemptLimiter.AttemptPermit attemptPermit;

    private static ValidatorFactory validatorFactory;
    private static Validator validator;

    private AuthService service;

    @BeforeAll
    static void initValidator() {
        validatorFactory = Validation.buildDefaultValidatorFactory();
        validator = validatorFactory.getValidator();
    }

    @AfterAll
    static void closeValidator() {
        validatorFactory.close();
    }

    @BeforeEach
    void setUp() {
        JwtProperties jwtProperties = new JwtProperties(
                "test-secret-at-least-32-bytes-long-0123456789",
                "urn:lab:shop:test", "shop-test", Duration.ofMinutes(10));
        when(passwordEncoder.encode("dummy-password")).thenReturn(DUMMY_HASH);
        lenient().when(loginAttemptLimiter.acquire(anyString(), anyString(), any(UUID.class)))
                .thenReturn(attemptPermit);
        service = new AuthService(userRepository, cartRepository, passwordEncoder, jwtService, jwtProperties,
                new BusinessClock(Clock.systemUTC()), loginAttemptLimiter, validator);
    }

    @Test
    @DisplayName("register нормализует login и создаёт пользователя с пустой корзиной")
    void registerCreatesUserAndCart() {
        when(passwordEncoder.encode(VALID_PASSWORD)).thenReturn("real-hash");
        when(userRepository.insert("alice", "Alice", "alice@example.com", "real-hash")).thenReturn(10L);

        RegisterRequest request = new RegisterRequest("  Alice  ", VALID_PASSWORD, "Alice", "alice@example.com");
        User user = service.register(request);

        assertThat(user.getId()).isEqualTo(10L);
        assertThat(user.getLogin()).isEqualTo("alice");
        verify(cartRepository).createEmpty(eq(10L), any(Instant.class));
    }

    @Test
    @DisplayName("Занятые login/email превращаются в ConflictException, корзина не создаётся")
    void registerWithDuplicateKeyIsConflict() {
        when(passwordEncoder.encode(VALID_PASSWORD)).thenReturn("real-hash");
        when(userRepository.insert("alice", "Alice", "alice@example.com", "real-hash"))
                .thenThrow(new DuplicateKeyException("duplicate"));

        RegisterRequest request = new RegisterRequest("alice", VALID_PASSWORD, "Alice", "alice@example.com");

        assertThatThrownBy(() -> service.register(request)).isInstanceOf(ConflictException.class);
        verify(cartRepository, never()).createEmpty(anyLong(), any(Instant.class));
    }

    @Test
    @DisplayName("Нарушение ограничений БД при вставке пользователя даёт BadRequestException, корзина не создаётся")
    void registerMapsDataIntegrityViolationToBadRequest() {
        when(passwordEncoder.encode(VALID_PASSWORD)).thenReturn("real-hash");
        when(userRepository.insert("alice", "Alice", "alice@example.com", "real-hash"))
                .thenThrow(new DataIntegrityViolationException("constraint violation"));

        RegisterRequest request = new RegisterRequest("alice", VALID_PASSWORD, "Alice", "alice@example.com");

        assertThatThrownBy(() -> service.register(request)).isInstanceOf(BadRequestException.class);
        verify(cartRepository, never()).createEmpty(anyLong(), any(Instant.class));
    }

    @Test
    @DisplayName("name длиннее 100 символов отклоняется до хеширования пароля и обращения к БД")
    void registerRejectsTooLongNameBeforeHashing() {
        RegisterRequest request = new RegisterRequest("alice", VALID_PASSWORD, "n".repeat(101), "alice@example.com");

        assertThatThrownBy(() -> service.register(request)).isInstanceOf(BadRequestException.class);
        verify(passwordEncoder, never()).encode(VALID_PASSWORD);
        verifyNoInteractions(userRepository, cartRepository);
    }

    @Test
    @DisplayName("name длиной ровно 100 символов после trim принимается")
    void registerAcceptsMaxLengthNameAfterTrim() {
        String maxName = "n".repeat(100);
        when(passwordEncoder.encode(VALID_PASSWORD)).thenReturn("real-hash");
        when(userRepository.insert("alice", maxName, "alice@example.com", "real-hash")).thenReturn(11L);

        User user = service.register(new RegisterRequest("alice", VALID_PASSWORD, "  " + maxName + "  ", "alice@example.com"));

        assertThat(user.getName()).isEqualTo(maxName);
    }

    @ParameterizedTest
    @ValueSource(strings = {"abc", "aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa"})
    @DisplayName("Граничные длины login (3 и 32 символа) принимаются")
    void registerAcceptsBoundaryLoginLengths(String login) {
        when(passwordEncoder.encode(VALID_PASSWORD)).thenReturn("real-hash");
        when(userRepository.insert(login, "Alice", "alice@example.com", "real-hash")).thenReturn(12L);

        User user = service.register(new RegisterRequest(login, VALID_PASSWORD, "Alice", "alice@example.com"));

        assertThat(user.getLogin()).isEqualTo(login);
    }

    @Test
    @DisplayName("login длиннее 32 символов отклоняется до обращения к репозиторию")
    void registerRejectsTooLongLogin() {
        RegisterRequest request = new RegisterRequest("a".repeat(33), VALID_PASSWORD, "Alice", "alice@example.com");

        assertThatThrownBy(() -> service.register(request)).isInstanceOf(BadRequestException.class);
        verifyNoInteractions(userRepository, cartRepository);
    }

    @Test
    @DisplayName("email нормализуется (trim/lowercase) и допускает максимальную длину 254 символа")
    void registerNormalizesEmailAndAcceptsMaxLength() {
        String maxEmail = "u".repeat(64) + "@" + "a".repeat(60) + "." + "b".repeat(60) + "." + "c".repeat(63) + ".com";
        assertThat(maxEmail).hasSize(254);
        when(passwordEncoder.encode(VALID_PASSWORD)).thenReturn("real-hash");
        when(userRepository.insert("alice", "Alice", maxEmail, "real-hash")).thenReturn(13L);

        User user = service.register(new RegisterRequest("alice", VALID_PASSWORD, "Alice", "  " + maxEmail.toUpperCase() + "  "));

        assertThat(user.getEmail()).isEqualTo(maxEmail);
    }

    @ParameterizedTest
    @ValueSource(strings = {
            "not-an-email",
            "a@localhost",
            "a@b..c",
            ".a@b.com",
            "a.@b.com",
            "a..b@c.com",
            "a@-b.com",
            "a@b-.com",
            "a@b.com.",
            "a@@b.com"
    })
    @DisplayName("Некорректные форматы email отклоняются до обращения к репозиторию")
    void registerRejectsInvalidEmails(String email) {
        RegisterRequest request = new RegisterRequest("alice", VALID_PASSWORD, "Alice", email);

        assertThatThrownBy(() -> service.register(request)).isInstanceOf(BadRequestException.class);
        verifyNoInteractions(userRepository, cartRepository);
    }

    @Test
    @DisplayName("email с локальной частью > 64, меткой домена > 63 или общей длиной > 254 отклоняется")
    void registerRejectsOverlengthEmailParts() {
        String longLocal = "u".repeat(65) + "@example.com";
        String longLabel = "user@" + "a".repeat(64) + ".com";
        String over254 = "u".repeat(64) + "@" + "a".repeat(60) + "." + "b".repeat(60) + "." + "c".repeat(63) + ".comx";
        assertThat(over254).hasSize(255);

        assertThatThrownBy(() -> service.register(new RegisterRequest("alice", VALID_PASSWORD, "Alice", longLocal)))
                .isInstanceOf(BadRequestException.class);
        assertThatThrownBy(() -> service.register(new RegisterRequest("alice", VALID_PASSWORD, "Alice", longLabel)))
                .isInstanceOf(BadRequestException.class);
        assertThatThrownBy(() -> service.register(new RegisterRequest("alice", VALID_PASSWORD, "Alice", over254)))
                .isInstanceOf(BadRequestException.class);
        verifyNoInteractions(userRepository, cartRepository);
    }

    @Test
    @DisplayName("Длина пароля проверяется в UTF-8 байтах (8..72) без trim пробелов")
    void registerValidatesPasswordUtf8BytesWithoutTrimming() {
        String minCyrillic = "абвг"; // 4 символа = 8 байт UTF-8
        String maxCyrillic = "я".repeat(36); // 36 символов = 72 байта UTF-8
        String spacedPassword = "  pass  "; // 8 байт с пробелами по краям

        when(passwordEncoder.encode(anyString())).thenReturn("real-hash");
        when(userRepository.insert(anyString(), eq("Alice"), eq("alice@example.com"), eq("real-hash"))).thenReturn(14L);

        service.register(new RegisterRequest("alice1", minCyrillic, "Alice", "alice@example.com"));
        service.register(new RegisterRequest("alice2", maxCyrillic, "Alice", "alice@example.com"));
        service.register(new RegisterRequest("alice3", spacedPassword, "Alice", "alice@example.com"));
        verify(passwordEncoder).encode(spacedPassword);

        assertThatThrownBy(() -> service.register(new RegisterRequest("alice4", "абв", "Alice", "alice@example.com")))
                .isInstanceOf(BadRequestException.class);
        assertThatThrownBy(() -> service.register(new RegisterRequest("alice5", "я".repeat(37), "Alice", "alice@example.com")))
                .isInstanceOf(BadRequestException.class);
    }

    @Test
    @DisplayName("login короче 3 символов отклоняется до обращения к репозиторию")
    void registerRejectsTooShortLogin() {
        RegisterRequest request = new RegisterRequest("ab", VALID_PASSWORD, "Alice", "alice@example.com");

        assertThatThrownBy(() -> service.register(request)).isInstanceOf(BadRequestException.class);
        verifyNoInteractions(userRepository, cartRepository);
    }

    @Test
    @DisplayName("login с недопустимыми символами отклоняется")
    void registerRejectsInvalidLoginCharacters() {
        RegisterRequest request = new RegisterRequest("alice!", VALID_PASSWORD, "Alice", "alice@example.com");

        assertThatThrownBy(() -> service.register(request)).isInstanceOf(BadRequestException.class);
        verifyNoInteractions(userRepository);
    }

    @Test
    @DisplayName("Пароль короче 8 байт отклоняется")
    void registerRejectsTooShortPassword() {
        RegisterRequest request = new RegisterRequest("alice", "short12", "Alice", "alice@example.com");

        assertThatThrownBy(() -> service.register(request)).isInstanceOf(BadRequestException.class);
        verifyNoInteractions(userRepository);
    }

    @Test
    @DisplayName("Пароль длиннее 72 байт отклоняется")
    void registerRejectsTooLongPassword() {
        RegisterRequest request = new RegisterRequest("alice", "x".repeat(73), "Alice", "alice@example.com");

        assertThatThrownBy(() -> service.register(request)).isInstanceOf(BadRequestException.class);
        verifyNoInteractions(userRepository);
    }

    @Test
    @DisplayName("Пустое имя отклоняется")
    void registerRejectsBlankName() {
        RegisterRequest request = new RegisterRequest("alice", VALID_PASSWORD, "  ", "alice@example.com");

        assertThatThrownBy(() -> service.register(request)).isInstanceOf(BadRequestException.class);
        verifyNoInteractions(userRepository);
    }

    @Test
    @DisplayName("Пустой email отклоняется")
    void registerRejectsBlankEmail() {
        RegisterRequest request = new RegisterRequest("alice", VALID_PASSWORD, "Alice", " ");

        assertThatThrownBy(() -> service.register(request)).isInstanceOf(BadRequestException.class);
        verifyNoInteractions(userRepository);
    }

    @Test
    @DisplayName("Некорректный формат email отклоняется до обращения к репозиторию")
    void registerRejectsInvalidEmailFormat() {
        RegisterRequest request = new RegisterRequest("alice", VALID_PASSWORD, "Alice", "not-an-email");

        assertThatThrownBy(() -> service.register(request)).isInstanceOf(BadRequestException.class);
        verifyNoInteractions(userRepository, cartRepository);
    }

    @Test
    @DisplayName("Корректные credentials возвращают токен и срок жизни из JwtProperties")
    void loginReturnsTokenForValidCredentials() {
        when(userRepository.findCredentialsByLogin("bob")).thenReturn(Optional.of(new UserCredentials(5L, "stored-hash")));
        when(passwordEncoder.matches(VALID_PASSWORD, "stored-hash")).thenReturn(true);
        when(jwtService.issue(5L)).thenReturn("token-value");

        LoginResult result = service.login(new LoginRequest("  Bob  ", VALID_PASSWORD), "127.0.0.1", UUID.randomUUID());

        assertThat(result.getAccessToken()).isEqualTo("token-value");
        assertThat(result.getTokenType()).isEqualTo(LoginResult.TokenTypeEnum.BEARER);
        assertThat(result.getExpiresIn()).isEqualTo(600);
        verify(attemptPermit).recordSuccess();
        verify(attemptPermit).close();
    }

    @Test
    @DisplayName("Неверный пароль существующего пользователя даёт 401, токен не выдаётся")
    void loginRejectsWrongPassword() {
        when(userRepository.findCredentialsByLogin("bob")).thenReturn(Optional.of(new UserCredentials(5L, "stored-hash")));
        when(passwordEncoder.matches(VALID_PASSWORD, "stored-hash")).thenReturn(false);

        assertThatThrownBy(() -> service.login(new LoginRequest("bob", VALID_PASSWORD), "127.0.0.1", UUID.randomUUID()))
                .isInstanceOf(UnauthorizedException.class);
        verify(jwtService, never()).issue(anyLong());
        verify(attemptPermit).recordFailure();
        verify(attemptPermit, never()).recordSuccess();
        verify(attemptPermit).close();
    }

    @Test
    @DisplayName("Несуществующий логин проверяется по dummy-хешу, чтобы не раскрыть его отсутствие")
    void loginForUnknownUserChecksDummyHash() {
        when(userRepository.findCredentialsByLogin("ghost")).thenReturn(Optional.empty());
        when(passwordEncoder.matches(VALID_PASSWORD, DUMMY_HASH)).thenReturn(false);

        assertThatThrownBy(() -> service.login(new LoginRequest("ghost", VALID_PASSWORD), "127.0.0.1", UUID.randomUUID()))
                .isInstanceOf(UnauthorizedException.class);
        verify(passwordEncoder).matches(VALID_PASSWORD, DUMMY_HASH);
        verify(jwtService, never()).issue(anyLong());
        verify(attemptPermit).recordFailure();
        verify(attemptPermit).close();
    }

    @Test
    @DisplayName("Пароль с недопустимой длиной отклоняется до обращения к репозиторию и лимитеру")
    void loginRejectsInvalidPasswordLength() {
        assertThatThrownBy(() -> service.login(new LoginRequest("bob", "short"), "127.0.0.1", UUID.randomUUID()))
                .isInstanceOf(BadRequestException.class);
        verifyNoInteractions(userRepository, jwtService, loginAttemptLimiter);
    }

    @Test
    @DisplayName("Превышение лимита не обращается к репозиторию и не выдаёт токен")
    void loginRejectsRateLimitedRequestBeforePasswordCheck() {
        when(loginAttemptLimiter.acquire(anyString(), anyString(), any(UUID.class)))
                .thenThrow(new RateLimitedException(7));

        assertThatThrownBy(() -> service.login(new LoginRequest("bob", VALID_PASSWORD), "127.0.0.1", UUID.randomUUID()))
                .isInstanceOf(RateLimitedException.class);
        verifyNoInteractions(userRepository, jwtService);
        verify(passwordEncoder, never()).matches(anyString(), anyString());
    }
}
