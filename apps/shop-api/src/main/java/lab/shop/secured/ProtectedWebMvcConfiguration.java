package lab.shop.secured;

import lombok.RequiredArgsConstructor;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Profile;
import org.springframework.web.servlet.config.annotation.InterceptorRegistry;
import org.springframework.web.servlet.config.annotation.WebMvcConfigurer;

@Configuration
@Profile("protected")
@RequiredArgsConstructor
public class ProtectedWebMvcConfiguration implements WebMvcConfigurer {

    private final ProtectedRequestValidationInterceptor requestValidationInterceptor;

    @Override
    public void addInterceptors(InterceptorRegistry registry) {
        registry.addInterceptor(requestValidationInterceptor);
    }
}
