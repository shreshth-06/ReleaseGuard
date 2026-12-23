package com.releaseguard.core.config;

import com.releaseguard.core.auth.CurrentUser;
import com.releaseguard.core.auth.SessionAuthenticationFilter;
import com.releaseguard.core.auth.Sessions;
import com.releaseguard.core.common.ApiError;
import jakarta.servlet.DispatcherType;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Profile;
import org.springframework.core.annotation.Order;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.http.SessionCreationPolicy;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.core.userdetails.UserDetailsService;
import org.springframework.security.core.userdetails.UsernameNotFoundException;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.security.web.authentication.AnonymousAuthenticationFilter;
import org.springframework.security.web.csrf.CookieCsrfTokenRepository;
import org.springframework.security.web.csrf.CsrfException;
import tools.jackson.databind.json.JsonMapper;

@Configuration
public class SecurityConfig {

    private final JsonMapper mapper;

    SecurityConfig(JsonMapper mapper) {
        this.mapper = mapper;
    }

    @Bean
    @Order(1)
    @Profile("local")
    SecurityFilterChain diagnostics(HttpSecurity http) throws Exception {
        return http.securityMatcher("/internal/diagnostics/**")
                .authorizeHttpRequests(auth -> auth.anyRequest().permitAll())
                .csrf(csrf -> csrf.disable())
                .sessionManagement(s -> s.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
                .build();
    }

    @Bean
    @Order(2)
    SecurityFilterChain api(HttpSecurity http, Sessions sessions, CookieCsrfTokenRepository csrfTokens)
            throws Exception {
        return http
                .authorizeHttpRequests(auth -> auth
                        .dispatcherTypeMatchers(DispatcherType.ASYNC).permitAll()
                        .requestMatchers("/actuator/health", "/actuator/health/liveness", "/actuator/health/readiness")
                        .permitAll()
                        .requestMatchers(HttpMethod.POST, "/api/v1/auth/login").permitAll()
                        .requestMatchers("/api/v1/auth/me", "/api/v1/auth/logout", "/api/v1/auth/password")
                        .authenticated()
                        .requestMatchers("/api/v1/**").hasAuthority(SessionAuthenticationFilter.MEMBER)
                        .anyRequest().denyAll())
                .addFilterBefore(new SessionAuthenticationFilter(sessions), AnonymousAuthenticationFilter.class)
                .csrf(csrf -> csrf.spa().csrfTokenRepository(csrfTokens))
                .formLogin(form -> form.disable())
                .httpBasic(basic -> basic.disable())
                .logout(logout -> logout.disable())
                .requestCache(cache -> cache.disable())
                // Shreshth :: Spring's filter would replace the session ID on every request and break parallel ones. Sessions.start does it.
                .sessionManagement(s -> s.disable())
                .exceptionHandling(e -> e
                        .authenticationEntryPoint((request, response, ex) ->
                                write(request, response, HttpStatus.UNAUTHORIZED, "UNAUTHORIZED", "Sign in to continue."))
                        .accessDeniedHandler(this::refuse))
                .build();
    }

    @Bean
    CookieCsrfTokenRepository csrfTokens(@Value("${server.servlet.session.cookie.secure}") boolean secure) {
        var repository = CookieCsrfTokenRepository.withHttpOnlyFalse();
        repository.setCookieCustomizer(cookie -> cookie.secure(secure).sameSite("Strict"));
        return repository;
    }

    @Bean
    UserDetailsService unused() {
        return username -> {
            throw new UsernameNotFoundException("Not used");
        };
    }

    private void refuse(HttpServletRequest request, HttpServletResponse response, Exception ex) throws IOException {
        var authentication = SecurityContextHolder.getContext().getAuthentication();
        if (ex instanceof CsrfException) {
            write(request, response, HttpStatus.FORBIDDEN, "CSRF_TOKEN_INVALID", "Reload the page and try again.");
        } else if (authentication != null && authentication.getPrincipal() instanceof CurrentUser user
                && user.mustChangePassword()) {
            write(request, response, HttpStatus.FORBIDDEN, "PASSWORD_CHANGE_REQUIRED", "Choose a new password first.");
        } else {
            write(request, response, HttpStatus.FORBIDDEN, "FORBIDDEN", "You do not have access to this.");
        }
    }

    private void write(HttpServletRequest request, HttpServletResponse response, HttpStatus status, String code,
                       String message)
            throws IOException {
        response.setStatus(status.value());
        response.setContentType(MediaType.APPLICATION_JSON_VALUE);
        mapper.writeValue(response.getOutputStream(), ApiError.of(status, code, message, request));
    }
}
