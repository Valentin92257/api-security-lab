package lab.shop.logging;

import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.boot.http.client.ClientHttpRequestFactoryBuilder;
import org.springframework.boot.http.client.HttpClientSettings;
import org.springframework.boot.http.client.HttpRedirects;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.HttpHeaders;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.support.RestClientAdapter;
import org.springframework.web.client.support.RestClientHttpServiceGroupConfigurer;
import org.springframework.web.service.invoker.HttpServiceProxyFactory;
import org.springframework.web.service.registry.ImportHttpServices;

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
                .requestFactory(ClientHttpRequestFactoryBuilder.jdk().build(settings));
        if (properties.hasShopToken()) {
            builder.defaultHeader(HttpHeaders.AUTHORIZATION, "Bearer " + properties.shopToken());
        }
    }
}
