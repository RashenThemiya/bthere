package com.jobhub.config;

import com.jobhub.security.JwtAuthenticationFilter;
import jakarta.servlet.http.HttpServletResponse;
import lombok.RequiredArgsConstructor;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.security.config.annotation.method.configuration.EnableMethodSecurity;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.http.SessionCreationPolicy;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.security.web.authentication.UsernamePasswordAuthenticationFilter;
import org.springframework.web.cors.CorsConfiguration;
import org.springframework.web.cors.CorsConfigurationSource;
import org.springframework.web.cors.UrlBasedCorsConfigurationSource;

import java.util.List;

@Configuration
@EnableMethodSecurity
@RequiredArgsConstructor
public class SecurityConfig {

    private final JwtAuthenticationFilter jwtAuthenticationFilter;

    @Bean
    public PasswordEncoder passwordEncoder() {
        return new BCryptPasswordEncoder(12);
    }

    @Bean
    public CorsConfigurationSource corsConfigurationSource() {
        CorsConfiguration configuration = new CorsConfiguration();
        configuration.setAllowedOrigins(List.of(
                "http://localhost:5173",
                "http://localhost:54421",
                "https://bthere-admin-web.vercel.app",
                "https://bthere-admin-staging-backend.vercel.app"
        ));
        configuration.setAllowedMethods(List.of(
                "GET", "POST", "PUT", "PATCH", "DELETE", "OPTIONS"
        ));
        configuration.setAllowedHeaders(List.of(
                HttpHeaders.CONTENT_TYPE,
                HttpHeaders.AUTHORIZATION,
                "Idempotency-Key",
                HttpHeaders.IF_MATCH
        ));
        configuration.setExposedHeaders(List.of(HttpHeaders.ETAG));
        configuration.setMaxAge(3600L);

        UrlBasedCorsConfigurationSource source = new UrlBasedCorsConfigurationSource();
        source.registerCorsConfiguration("/**", configuration);
        return source;
    }

    @Bean
    public SecurityFilterChain securityFilterChain(HttpSecurity http) throws Exception {
        return http
                .cors(cors -> cors.configurationSource(corsConfigurationSource()))
                .csrf(csrf -> csrf.disable())
                .sessionManagement(session -> session
                        .sessionCreationPolicy(SessionCreationPolicy.STATELESS))
                .authorizeHttpRequests(authorize -> authorize
                        .requestMatchers(HttpMethod.OPTIONS, "/**").permitAll()
                        .requestMatchers(HttpMethod.GET, "/actuator/health", "/actuator/health/liveness", "/actuator/health/readiness").permitAll()
                        .requestMatchers(HttpMethod.POST, "/api/v1/payments/payhere/booking-notify").permitAll()
                        .requestMatchers(HttpMethod.POST, "/api/v1/payments/genie/webhook").permitAll()
                        .requestMatchers(HttpMethod.GET, "/api/v1/payments/genie/return").permitAll()
                        .requestMatchers(HttpMethod.GET, "/pay/*", "/.well-known/assetlinks.json",
                                "/.well-known/apple-app-site-association", "/apple-app-site-association").permitAll()
                        .requestMatchers(HttpMethod.GET, "/api/v1/public/profile-photos/**").permitAll()
                        .requestMatchers(HttpMethod.GET, "/api/v1/public/service-icons/*").permitAll()
                        .requestMatchers(HttpMethod.GET, "/api/v1/public/icon-manifest").permitAll()
                        .requestMatchers(HttpMethod.GET, "/api/v1/markets/*/banners").permitAll()
                        .requestMatchers(HttpMethod.GET, "/api/v1/legal-documents/current").permitAll()
                        .requestMatchers(
                                "/api/v1/auth/login",
                                "/api/v1/auth/password/phone/request",
                                "/api/v1/auth/password/phone/verify",
                                "/api/v1/auth/password/phone/reset",
                                "/api/v1/auth/register",
                                "/api/v1/auth/refresh",
                                "/api/v1/auth/logout",
                                "/api/v1/auth/google",
                                "/api/v1/auth/otp/request",
                                "/api/v1/auth/otp/verify",
                                "/api/v1/auth/email/verify",
                                "/api/v1/auth/email/resend",
                                "/error"
                        ).permitAll()
                        .requestMatchers("/ws/customers/**").hasRole("CUSTOMER")
                        .requestMatchers("/ws/providers/**").hasRole("SERVICE_PROVIDER")
                        .anyRequest().authenticated())
                .exceptionHandling(exceptions -> exceptions
                        .authenticationEntryPoint((request, response, exception) ->
                                response.sendError(HttpServletResponse.SC_UNAUTHORIZED, "Unauthorized"))
                        .accessDeniedHandler((request, response, exception) ->
                                response.sendError(HttpServletResponse.SC_FORBIDDEN, "Forbidden")))
                .addFilterBefore(jwtAuthenticationFilter, UsernamePasswordAuthenticationFilter.class)
                .build();
    }
}
