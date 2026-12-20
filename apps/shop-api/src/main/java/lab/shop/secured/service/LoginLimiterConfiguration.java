package lab.shop.secured.service;

import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Profile;

@Configuration(proxyBeanMethods = false)
@Profile("protected")
@EnableConfigurationProperties(LoginLimiterProperties.class)
public class LoginLimiterConfiguration {
}
