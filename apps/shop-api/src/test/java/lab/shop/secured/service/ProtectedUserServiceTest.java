package lab.shop.secured.service;

import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.AppenderBase;
import lab.contracts.shop.model.User;
import lab.shop.api.exception.BadRequestException;
import lab.shop.api.exception.NotFoundException;
import lab.shop.application.model.UserProfile;
import lab.shop.application.repository.UserRepository;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.slf4j.LoggerFactory;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationToken;
import org.springframework.web.context.request.RequestContextHolder;
import org.springframework.web.context.request.ServletRequestAttributes;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.CopyOnWriteArrayList;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class ProtectedUserServiceTest {

    private static final long CURRENT_USER_ID = 1L;
    private static final long OTHER_USER_ID = 2L;

    @Mock
    private UserRepository userRepository;

    private ProtectedUserService service;

    @BeforeEach
    void setUp() {
        service = new ProtectedUserService(userRepository);
        Jwt jwt = Jwt.withTokenValue("token")
                .header("alg", "HS256")
                .subject(Long.toString(CURRENT_USER_ID))
                .build();
        SecurityContextHolder.getContext().setAuthentication(new JwtAuthenticationToken(jwt));
    }

    @AfterEach
    void tearDown() {
        SecurityContextHolder.clearContext();
        RequestContextHolder.resetRequestAttributes();
    }

    @Test
    @DisplayName("getUser возвращает собственный профиль")
    void returnsOwnProfile() {
        when(userRepository.findProfile(CURRENT_USER_ID))
                .thenReturn(Optional.of(new UserProfile(CURRENT_USER_ID, "alice", "Alice", "alice@example.com")));

        User user = service.getUser(CURRENT_USER_ID);

        assertThat(user).isEqualTo(new User(CURRENT_USER_ID, "alice", "Alice", "alice@example.com"));
    }

    @Test
    @DisplayName("Чужой профиль отклоняется 404 без обращения к БД")
    void rejectsForeignProfileWith404() {
        assertThatThrownBy(() -> service.getUser(OTHER_USER_ID)).isInstanceOf(NotFoundException.class);
        verifyNoInteractions(userRepository);
    }

    @Test
    @DisplayName("Отсутствующий профиль возвращает 404")
    void missingOwnProfileReturns404() {
        when(userRepository.findProfile(CURRENT_USER_ID)).thenReturn(Optional.empty());

        assertThatThrownBy(() -> service.getUser(CURRENT_USER_ID)).isInstanceOf(NotFoundException.class);
    }

    @ParameterizedTest
    @ValueSource(longs = {0L, -1L, 9_007_199_254_740_992L})
    @DisplayName("userId вне диапазона 1..9007199254740991 отклоняется 400 до обращения к БД")
    void rejectsOutOfRangeUserId(long invalidId) {
        assertThatThrownBy(() -> service.getUser(invalidId)).isInstanceOf(BadRequestException.class);
        verifyNoInteractions(userRepository);
    }

    @Test
    @DisplayName("Максимальный валидный userId 9007199254740991 принимается при совпадении с субъектом")
    void acceptsMaxValidUserId() {
        long maxId = ProtectedInputValidator.MAX_ID;
        Jwt jwt = Jwt.withTokenValue("token")
                .header("alg", "HS256")
                .subject(Long.toString(maxId))
                .build();
        SecurityContextHolder.getContext().setAuthentication(new JwtAuthenticationToken(jwt));
        when(userRepository.findProfile(maxId))
                .thenReturn(Optional.of(new UserProfile(maxId, "alice", "Alice", "alice@example.com")));

        assertThat(service.getUser(maxId).getId()).isEqualTo(maxId);
    }

    @Test
    @DisplayName("DecisionLog фиксирует OWNER_MATCH, OWNER_MISMATCH и INVALID_ID_RANGE при активном HTTP-контексте")
    void recordsDecisionsWhenRequestContextPresent() {
        Logger logger = (Logger) LoggerFactory.getLogger("lab.decision");
        JsonMapper mapper = JsonMapper.builder().build();
        List<JsonNode> decisions = new CopyOnWriteArrayList<>();
        AppenderBase<ILoggingEvent> appender = new AppenderBase<>() {
            @Override
            protected void append(ILoggingEvent event) {
                decisions.add(mapper.readTree(event.getFormattedMessage()));
            }
        };
        appender.start();
        logger.addAppender(appender);
        String requestId = UUID.randomUUID().toString();
        try {
            MockHttpServletRequest request = new MockHttpServletRequest();
            request.addHeader("X-Request-Id", requestId);
            RequestContextHolder.setRequestAttributes(new ServletRequestAttributes(request));

            when(userRepository.findProfile(CURRENT_USER_ID))
                    .thenReturn(Optional.of(new UserProfile(CURRENT_USER_ID, "alice", "Alice", "alice@example.com")));
            service.getUser(CURRENT_USER_ID);
            assertThatThrownBy(() -> service.getUser(OTHER_USER_ID)).isInstanceOf(NotFoundException.class);
            assertThatThrownBy(() -> service.getUser(0L)).isInstanceOf(BadRequestException.class);
        } finally {
            logger.detachAppender(appender);
            appender.stop();
        }

        List<JsonNode> own = decisions.stream()
                .filter(node -> requestId.equals(node.path("requestId").asString()))
                .toList();
        assertThat(own).extracting(node -> node.get("policyId").asString() + ":" + node.get("decision").asString() + ":" + node.get("reason").asString())
                .containsExactly(
                        "shop.object-owner:ALLOW:OWNER_MATCH",
                        "shop.object-owner:BLOCK:OWNER_MISMATCH",
                        "shop.request-validation:BLOCK:INVALID_ID_RANGE"
                );
    }
}
