package lab.detector.engine;

import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.annotation.Order;

@Configuration(proxyBeanMethods = false)
@EnableConfigurationProperties(BolaProperties.class)
class RuleFamilyConfiguration {
    @Bean
    @Order(1)
    RuleFamilyFactory credentialStuffingFactory() {
        return CredentialStuffingDetector::new;
    }

    @Bean
    @Order(2)
    RuleFamilyFactory bolaFactory(BolaProperties properties) {
        var resources = properties.byRoute();
        return () -> new BolaDetector(resources);
    }
}
