package lab.shop.logging;

import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.boot.http.client.ClientHttpRequestFactoryBuilder;
import org.springframework.boot.http.client.HttpClientSettings;
import org.springframework.boot.http.client.HttpRedirects;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.retry.RetryException;
import org.springframework.core.retry.RetryPolicy;
import org.springframework.core.retry.RetryTemplate;
import org.springframework.http.HttpHeaders;
import org.springframework.http.client.ClientHttpRequestInterceptor;
import org.springframework.http.client.ClientHttpResponse;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.support.RestClientAdapter;
import org.springframework.web.client.support.RestClientHttpServiceGroupConfigurer;
import org.springframework.web.service.invoker.HttpServiceProxyFactory;
import org.springframework.web.service.registry.ImportHttpServices;

import java.io.IOException;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicReference;

@Configuration(proxyBeanMethods = false)
@EnableConfigurationProperties({AccessLogProperties.class, DetectorProperties.class})
@ImportHttpServices(group = "detector", types = DetectorClient.class)
public class LoggingConfiguration {

    @Bean
    RestClientHttpServiceGroupConfigurer detectorClientConfigurer(DetectorProperties properties) {
        return groups -> groups.filterByName("detector")
                .forEachClient((_, builder) -> configureDetectorClient(builder, properties));
    }

    static DetectorClient createDetectorClient(DetectorProperties properties) {
        RestClient.Builder builder = RestClient.builder();
        configureDetectorClient(builder, properties);
        return HttpServiceProxyFactory.builderFor(RestClientAdapter.create(builder.build()))
                .build()
                .createClient(DetectorClient.class);
    }

    private static void configureDetectorClient(RestClient.Builder builder, DetectorProperties properties) {
        HttpClientSettings settings = HttpClientSettings.defaults()
                .withTimeouts(properties.connectTimeout(), properties.requestTimeout())
                .withRedirects(HttpRedirects.DONT_FOLLOW);
        builder.baseUrl(properties.url().toString())
                .requestFactory(ClientHttpRequestFactoryBuilder.jdk().build(settings))
                .requestInterceptor(retryInterceptor(properties));
        if (properties.hasShopToken()) {
            builder.defaultHeader(HttpHeaders.AUTHORIZATION, "Bearer " + properties.shopToken());
        }
    }

    private static ClientHttpRequestInterceptor retryInterceptor(DetectorProperties properties) {
        RetryPolicy policy = RetryPolicy.builder()
                .maxRetries(properties.maxRetries())
                .delay(properties.retryInitialDelay())
                .maxDelay(properties.retryMaxDelay())
                .multiplier(2.0)
                .includes(IOException.class, RetryableStatusException.class)
                .build();
        RetryTemplate retryTemplate = new RetryTemplate(policy);

        return (request, body, execution) -> {
            AtomicReference<ClientHttpResponse> lastResponse = new AtomicReference<>();
            try {
                return retryTemplate.execute(() -> {
                    ClientHttpResponse previous = lastResponse.getAndSet(null);
                    if (previous != null) {
                        previous.close();
                    }
                    request.getHeaders().set("X-Request-Id", UUID.randomUUID().toString());
                    ClientHttpResponse response = execution.execute(request, body);
                    int status = response.getStatusCode().value();
                    if (status >= 500 || status == 429) {
                        lastResponse.set(response);
                        throw new RetryableStatusException(status);
                    }
                    return response;
                });
            } catch (RetryException e) {
                ClientHttpResponse response = lastResponse.getAndSet(null);
                if (response != null) {
                    return response;
                }
                if (e.getCause() instanceof IOException ioException) {
                    throw ioException;
                }
                if (e.getCause() instanceof RuntimeException runtimeException) {
                    throw runtimeException;
                }
                throw new IOException("Ошибка повторной отправки запроса в Detector", e.getCause());
            }
        };
    }

    private static final class RetryableStatusException extends RuntimeException {
        private RetryableStatusException(int status) {
            super("Повторяемый HTTP-статус Detector: " + status);
        }
    }
}
