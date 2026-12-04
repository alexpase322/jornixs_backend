package com.apv.chronotrack.config;

import com.apv.chronotrack.service.CompanyAccess;
import com.apv.chronotrack.utils.JsonError;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.security.authentication.AuthenticationProvider;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.annotation.web.configuration.EnableWebSecurity;
import org.springframework.security.config.annotation.web.configurers.AbstractHttpConfigurer;
import org.springframework.security.config.http.SessionCreationPolicy;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.security.web.authentication.Http403ForbiddenEntryPoint;
import org.springframework.security.web.authentication.UsernamePasswordAuthenticationFilter;
import org.springframework.web.cors.CorsConfiguration;
import org.springframework.web.cors.CorsConfigurationSource;
import org.springframework.web.cors.UrlBasedCorsConfigurationSource;
import java.util.Arrays;
import java.util.List;

import lombok.RequiredArgsConstructor;

@Configuration
@EnableWebSecurity
@RequiredArgsConstructor
public class SecurityConfig {

    // Estos son los componentes que necesitaremos crear después.
    // Los inyectamos aquí para usarlos en la configuración.
    private final JwtAuthenticationFilter jwtAuthFilter;
    private final AuthenticationProvider authenticationProvider;

    @Bean
    public SecurityFilterChain securityFilterChain(HttpSecurity http) throws Exception {
        http
                .csrf(AbstractHttpConfigurer::disable)
                .cors(cors -> cors.configurationSource(corsConfigurationSource()))
                .authorizeHttpRequests(auth -> auth
                        // Administrator only, before the public rules that also match these paths
                        .requestMatchers("/api/auth/invite", "/api/payments/cancel-subscription",
                                "/api/payments/create-portal-session").hasAuthority("ROLE_ADMINISTRADOR")
                        // Las rutas para autenticación (login, registro) son públicas.
                        .requestMatchers("/api/auth/**").permitAll()
                        // The platform panel has its own chain (PlatformSecurityConfig); nothing of this one opens it
                        .requestMatchers("/api/platform/**").denyAll()
                        // Scanned signs: the phone's own cookie is checked by the scan service
                        .requestMatchers("/api/scan/**").permitAll()
                        .requestMatchers("/api/reports/**").authenticated()
                        // Rutas específicas para el administrador.
                        .requestMatchers("/api/admin/**").hasAuthority("ROLE_ADMINISTRADOR")
                        // Rutas específicas para el trabajador.
                        .requestMatchers("/api/worker/**").hasAuthority("ROLE_TRABAJADOR")
                        .requestMatchers("/api/profile/**").hasAuthority("ROLE_TRABAJADOR")
                        .requestMatchers("/api/test/**").permitAll() // <-- Añade esta línea
                        .requestMatchers("/api/webhooks/**").permitAll()
                        .requestMatchers("/api/auth/**", "/api/webhooks/**", "/api/test/**").permitAll()
                        .requestMatchers("/api/payments/**").permitAll() // <-- AÑADE ESTA LÍNEA
                        // Cualquier otra solicitud debe ser autenticada.
                        .anyRequest().authenticated()
                )

                // Refused as before, except that an administrator of a suspended company is told why
                .exceptionHandling(errors -> errors.authenticationEntryPoint((request, response, refused) -> {
                    if (CompanyAccess.wasSuspended(request)) {
                        JsonError.write(response, CompanyAccess.suspended());
                    } else {
                        new Http403ForbiddenEntryPoint().commence(request, response, refused);
                    }
                }))

                .sessionManagement(session -> session.sessionCreationPolicy(SessionCreationPolicy.STATELESS))

                .authenticationProvider(authenticationProvider)

                .addFilterBefore(jwtAuthFilter, UsernamePasswordAuthenticationFilter.class);

        return http.build();
    }
    @Bean
    public CorsConfigurationSource corsConfigurationSource() {
        CorsConfiguration configuration = new CorsConfiguration();

        configuration.setAllowedOrigins(List.of(
                "https://www.jornixs.com",
                "https://jornixs.com",
                "http://localhost:4200"
        ));

        configuration.setAllowedMethods(Arrays.asList("GET", "POST", "PUT", "DELETE", "OPTIONS"));

        configuration.setAllowedHeaders(Arrays.asList("Authorization", "Content-Type"));

        configuration.setAllowCredentials(true);

        UrlBasedCorsConfigurationSource source = new UrlBasedCorsConfigurationSource();
        source.registerCorsConfiguration("/**", configuration);

        return source;
    }
}
