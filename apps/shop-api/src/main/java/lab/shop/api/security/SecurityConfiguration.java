package lab.shop.api.security;

import com.nimbusds.jose.jwk.source.ImmutableSecret;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import lab.shop.runtime.RuntimeProperties;
import lab.shop.runtime.RuntimeServiceAccessFilter;
import org.jspecify.annotations.NonNull;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.annotation.Order;
import org.springframework.security.config.Customizer;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.annotation.web.configuration.EnableWebSecurity;
import org.springframework.security.config.annotation.web.configurers.AbstractHttpConfigurer;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.security.oauth2.jwt.JwtEncoder;
import org.springframework.security.oauth2.jwt.NimbusJwtEncoder;
import org.springframework.security.oauth2.server.resource.web.authentication.BearerTokenAuthenticationFilter;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.security.web.authentication.AnonymousAuthenticationFilter;
import org.springframework.web.filter.OncePerRequestFilter;

import java.io.IOException;
import java.time.Clock;

import static org.springframework.security.config.http.SessionCreationPolicy.STATELESS;

@Configuration
@EnableWebSecurity
@EnableConfigurationProperties({JwtProperties.class, RuntimeProperties.class})
class SecurityConfiguration {

    @Bean
    @Order(1)
    SecurityFilterChain runtimeChain(HttpSecurity http,
                                     RuntimeProperties runtimeProperties,
                                     DelegatingAuthenticationEntryPoint entryPoint,
                                     @Value("${openapi.gatewayShopRuntime.base-path:/internal/v1}") String runtimeBasePath) {
        String normalizedBasePath = runtimeBasePath.endsWith("/")
                ? runtimeBasePath.substring(0, runtimeBasePath.length() - 1)
                : runtimeBasePath;
        return http
                .securityMatcher(normalizedBasePath + "/**")
                .csrf(AbstractHttpConfigurer::disable)
                .sessionManagement(s -> s.sessionCreationPolicy(STATELESS))
                .addFilterBefore(new RuntimeServiceAccessFilter(runtimeProperties), AnonymousAuthenticationFilter.class)
                .authorizeHttpRequests(a -> a.anyRequest().authenticated())
                .exceptionHandling(e -> e.authenticationEntryPoint(entryPoint))
                .build();
    }

    @Bean
    @Order(2)
    SecurityFilterChain chain(HttpSecurity http, DelegatingAuthenticationEntryPoint entryPoint,
                              @Value("${openapi.shop.base-path:/api/v1}") String basePath) {
        String normalizedBasePath = basePath.endsWith("/") ? basePath.substring(0, basePath.length() - 1) : basePath;
        return http
                .csrf(AbstractHttpConfigurer::disable)
                .sessionManagement(s -> s.sessionCreationPolicy(STATELESS))
                .authorizeHttpRequests(a -> a
                        .requestMatchers(
                                normalizedBasePath + "/auth/login",
                                normalizedBasePath + "/auth/register",
                                "/health")
                        .permitAll()
                        .anyRequest().authenticated())
                .oauth2ResourceServer(o -> o
                        .jwt(Customizer.withDefaults())
                        .authenticationEntryPoint(entryPoint))
                .addFilterAfter(authenticatedUserAttributeFilter(), BearerTokenAuthenticationFilter.class)
                .exceptionHandling(e -> e.authenticationEntryPoint(entryPoint))
                .build();
    }

    @Bean
    JwtEncoder jwtEncoder(JwtProperties jwtProperties) {
        return new NimbusJwtEncoder(new ImmutableSecret<>(JwtSupport.key(jwtProperties.secret())));
    }

    @Bean
    JwtDecoder jwtDecoder(JwtProperties jwtProperties, Clock clock) {
        return JwtSupport.decoder(jwtProperties, clock);
    }

    @Bean
    PasswordEncoder passwordEncoder() {
        return new BCryptPasswordEncoder();
    }

    private static OncePerRequestFilter authenticatedUserAttributeFilter() {
        return new OncePerRequestFilter() {
            @Override
            protected void doFilterInternal(@NonNull HttpServletRequest request,
                                            @NonNull HttpServletResponse response,
                                            @NonNull FilterChain filterChain) throws ServletException, IOException {
                AuthUtils.getOptUserId().ifPresent(
                        userId -> request.setAttribute(AuthUtils.USER_ID_ATTRIBUTE, userId));
                filterChain.doFilter(request, response);
            }
        };
    }
}
