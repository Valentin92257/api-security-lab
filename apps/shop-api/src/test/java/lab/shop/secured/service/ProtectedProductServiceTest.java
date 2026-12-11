package lab.shop.secured.service;

import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.AppenderBase;
import lab.contracts.shop.model.Product;
import lab.shop.api.exception.BadRequestException;
import lab.shop.application.model.CatalogProduct;
import lab.shop.application.repository.ProductRepository;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.slf4j.LoggerFactory;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.web.context.request.RequestContextHolder;
import org.springframework.web.context.request.ServletRequestAttributes;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import java.util.List;
import java.util.UUID;
import java.util.concurrent.CopyOnWriteArrayList;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
class ProtectedProductServiceTest {

    @Mock
    private ProductRepository productRepository;

    private ProtectedProductService service;

    @BeforeEach
    void setUp() {
        service = new ProtectedProductService(productRepository);
    }

    @AfterEach
    void tearDown() {
        RequestContextHolder.resetRequestAttributes();
    }

    @Test
    @DisplayName("searchProducts возвращает товары с валютой RUB")
    void searchProductsMapsCatalogProductsToDto() {
        when(productRepository.search("lamp")).thenReturn(List.of(
                new CatalogProduct(1L, "Amber Lamp", "Desk lighting", 1500, true),
                new CatalogProduct(2L, "Night Lamp", "Bedside", 900, true)));

        List<Product> result = service.searchProducts("lamp");

        assertThat(result).containsExactly(
                new Product(1L, "Amber Lamp", "Desk lighting", 1500, Product.CurrencyEnum.RUB),
                new Product(2L, "Night Lamp", "Bedside", 900, Product.CurrencyEnum.RUB));
    }

    @Test
    @DisplayName("Запрос длиной ровно 120 символов допускается")
    void searchProductsAllowsMaxLengthQuery() {
        String query = "a".repeat(120);
        when(productRepository.search(query)).thenReturn(List.of());

        assertThat(service.searchProducts(query)).isEmpty();
        verify(productRepository).search(query);
    }

    @Test
    @DisplayName("Запрос длиннее 120 символов отклоняется до обращения к репозиторию")
    void searchProductsRejectsTooLongQuery() {
        String query = "a".repeat(121);

        assertThatThrownBy(() -> service.searchProducts(query))
                .isInstanceOf(BadRequestException.class);
        verifyNoInteractions(productRepository);
    }

    @Test
    @DisplayName("Превышение длины q фиксируется в DecisionLog с причиной INVALID_QUERY_LENGTH")
    void searchProductsRecordsDecisionOnTooLongQuery() {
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

            assertThatThrownBy(() -> service.searchProducts("a".repeat(121)))
                    .isInstanceOf(BadRequestException.class);
        } finally {
            logger.detachAppender(appender);
            appender.stop();
        }

        assertThat(decisions).filteredOn(node -> requestId.equals(node.path("requestId").asString()))
                .singleElement()
                .satisfies(node -> {
                    assertThat(node.get("policyId").asString()).isEqualTo("shop.request-validation");
                    assertThat(node.get("decision").asString()).isEqualTo("BLOCK");
                    assertThat(node.get("reason").asString()).isEqualTo("INVALID_QUERY_LENGTH");
                });
    }
}
