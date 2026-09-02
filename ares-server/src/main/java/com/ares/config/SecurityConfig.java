package com.ares.config;

import com.ares.security.JwtFilter;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Lazy;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.security.authentication.AuthenticationManager;
import org.springframework.security.config.annotation.authentication.configuration.AuthenticationConfiguration;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.annotation.web.configuration.EnableWebSecurity;
import org.springframework.security.config.annotation.web.configurers.AbstractHttpConfigurer;
import org.springframework.security.config.http.SessionCreationPolicy;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.security.web.authentication.UsernamePasswordAuthenticationFilter;
import org.springframework.web.cors.CorsConfiguration;
import org.springframework.web.cors.CorsConfigurationSource;
import org.springframework.web.cors.UrlBasedCorsConfigurationSource;

import java.util.List;
import java.util.Arrays;

import static org.springframework.http.HttpMethod.DELETE;
import static org.springframework.http.HttpMethod.GET;
import static org.springframework.http.HttpMethod.OPTIONS;
import static org.springframework.http.HttpMethod.PATCH;
import static org.springframework.http.HttpMethod.POST;
import static org.springframework.http.HttpMethod.PUT;

@Configuration
@EnableWebSecurity
public class SecurityConfig {

    private final JwtFilter jwtFilter;

    @Value("${ares.allowed-origins}")
    private String allowedOrigins;

    public SecurityConfig(@Lazy JwtFilter jwtFilter) {
        this.jwtFilter = jwtFilter;
    }

    @Bean
    public SecurityFilterChain filterChain(HttpSecurity http) throws Exception {
        http
                .cors(cors -> cors.configurationSource(corsConfigurationSource()))
                .csrf(AbstractHttpConfigurer::disable)
                .sessionManagement(s -> s.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
                .authorizeHttpRequests(auth -> auth
                        .requestMatchers(OPTIONS, "/**").permitAll()
                        .requestMatchers(POST, "/api/auth/login", "/api/auth/register").permitAll()
                        .requestMatchers("/ws", "/ws/**").permitAll()
                        .requestMatchers("/api/admin/**").hasRole("ADMIN")
                        .requestMatchers(POST, "/api/robots").hasRole("ADMIN")
                        .requestMatchers(PATCH, "/api/robots/*/video").hasRole("ADMIN")
                        .requestMatchers(DELETE, "/api/robots/*").hasRole("ADMIN")
                        .requestMatchers(POST, "/api/missions/start").hasRole("ADMIN")
                        .requestMatchers(POST, "/api/missions/*/zones").hasRole("ADMIN")
                        .requestMatchers(DELETE, "/api/missions/*", "/api/missions/*/zones/*").hasRole("ADMIN")
                        .requestMatchers(POST, "/api/missions/*/end").hasRole("ADMIN")
                        .requestMatchers(PUT, "/api/missions/zones/*/assign").hasAnyRole("ADMIN", "OPERATOR")
                        .requestMatchers(PUT, "/api/missions/zones/*/release").hasAnyRole("ADMIN", "OPERATOR")
                        .requestMatchers(PUT, "/api/missions/zones/*/complete").hasAnyRole("ADMIN", "OPERATOR")
                        .requestMatchers(PUT, "/api/missions/zones/*/abort").hasAnyRole("ADMIN", "OPERATOR")
                        .requestMatchers(PATCH, "/api/missions/zones/*/status").hasRole("ADMIN")
                        .requestMatchers(POST, "/api/robots/*/command/**").hasAnyRole("ADMIN", "OPERATOR")
                        .requestMatchers(GET, "/api/robots/**", "/api/missions/**", "/api/sensors/**", "/api/survivors/**").authenticated()
                        .anyRequest().authenticated()
                )
                .addFilterBefore(jwtFilter, UsernamePasswordAuthenticationFilter.class);

        return http.build();
    }

    @Bean
    public CorsConfigurationSource corsConfigurationSource() {
        CorsConfiguration configuration = new CorsConfiguration();
        configuration.setAllowedOrigins(Arrays.stream(allowedOrigins.split(","))
                .map(String::trim)
                .filter(origin -> !origin.isEmpty())
                .toList());
        configuration.setAllowedMethods(List.of(
                "GET",
                "POST",
                "PUT",
                "PATCH",
                "DELETE",
                "OPTIONS"
        ));
        configuration.setAllowedHeaders(List.of("*"));
        configuration.setExposedHeaders(List.of("Authorization"));
        configuration.setAllowCredentials(true);

        UrlBasedCorsConfigurationSource source = new UrlBasedCorsConfigurationSource();
        source.registerCorsConfiguration("/**", configuration);
        return source;
    }

    @Bean
    public PasswordEncoder passwordEncoder() {
        return new BCryptPasswordEncoder();
    }

    @Bean
    public AuthenticationManager authenticationManager(
            AuthenticationConfiguration config) throws Exception {
        return config.getAuthenticationManager();
    }
}
