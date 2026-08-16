package com.company.invoiceagent.config;

import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.HttpMethod;
import org.springframework.security.config.Customizer;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.http.SessionCreationPolicy;
import org.springframework.security.core.userdetails.User;
import org.springframework.security.core.userdetails.UserDetailsService;
import org.springframework.security.provisioning.InMemoryUserDetailsManager;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.web.cors.CorsConfiguration;
import org.springframework.web.cors.CorsConfigurationSource;
import org.springframework.web.cors.UrlBasedCorsConfigurationSource;

import java.util.List;

/**
 * Configures HTTP Basic authentication with stateless sessions, using in-memory accounts
 * defined via {@link SecurityProperties}. Passwords are stored in plaintext and are
 * intended for local development use only, not production deployment.
 */
@Configuration
public class SecurityConfig {

    /**
     * Builds the in-memory user store from the accounts configured under
     * {@code invoice.security.users}.
     *
     * @param properties source of configured user accounts
     * @return an in-memory {@link UserDetailsService} containing those accounts
     */
    @Bean
    public UserDetailsService userDetailsService(SecurityProperties properties) {
        List<org.springframework.security.core.userdetails.UserDetails> users = properties.getUsers().stream()
                .map(user -> User.withUsername(user.getUsername())
                        // "{noop}" marks the password as plaintext (no hashing).
                        .password("{noop}" + user.getPassword())
                        .roles(user.getRole())
                        .build())
                .toList();
        return new InMemoryUserDetailsManager(users);
    }

    /**
     * Defines the HTTP security policy: stateless sessions, CORS, endpoint authorization
     * rules, and HTTP Basic authentication.
     *
     * @param http the security configuration builder
     * @return the assembled filter chain
     * @throws Exception if the security configuration cannot be built
     */
    @Bean
    public SecurityFilterChain securityFilterChain(HttpSecurity http) throws Exception {
        http
                .csrf(csrf -> csrf.disable())
                .cors(cors -> cors.configurationSource(corsConfigurationSource()))
                .sessionManagement(session -> session.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
                .headers(headers -> headers.frameOptions(frame -> frame.sameOrigin()))
                .authorizeHttpRequests(auth -> auth
                        .requestMatchers("/actuator/health").permitAll()
                        .requestMatchers(HttpMethod.OPTIONS, "/**").permitAll()
                        .requestMatchers("/h2-console/**").permitAll()
                        .requestMatchers("/swagger-ui/**", "/swagger-ui.html", "/v3/api-docs/**").permitAll()
                        .requestMatchers("/api/invoices/reviews/pending", "/api/invoices/*/review")
                        .hasRole("APPROVER")
                        .requestMatchers("/api/invoices/**", "/api/auth/me").authenticated()
                        .requestMatchers("/mock/approval/**").permitAll()
                        .anyRequest().authenticated())
                .httpBasic(Customizer.withDefaults());
        return http.build();
    }

    /** Allows cross-origin requests from the local Angular dev server. */
    private CorsConfigurationSource corsConfigurationSource() {
        CorsConfiguration configuration = new CorsConfiguration();
        configuration.setAllowedOrigins(List.of("http://localhost:4200"));
        configuration.setAllowedMethods(List.of("GET", "POST", "PUT", "DELETE", "OPTIONS"));
        configuration.setAllowedHeaders(List.of("Authorization", "Content-Type"));
        UrlBasedCorsConfigurationSource source = new UrlBasedCorsConfigurationSource();
        source.registerCorsConfiguration("/**", configuration);
        return source;
    }
}
