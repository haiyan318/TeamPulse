package org.example.teampulse.infrastructure;

import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.security.SecureRandom;
import java.util.Base64;
import javax.crypto.spec.SecretKeySpec;
import org.example.teampulse.api.ApiResponse;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.env.Environment;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.http.SessionCreationPolicy;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.security.oauth2.jwt.NimbusJwtDecoder;
import org.springframework.security.web.SecurityFilterChain;
import tools.jackson.databind.json.JsonMapper;

@Configuration(proxyBeanMethods = false)
class SecurityConfiguration {
    @Bean
    JwtDecoder jwtDecoder(@Value("${teampulse.jwt.secret}") String secret, Environment env) {
        byte[] key;
        if (secret.isBlank() && env.matchesProfiles("dev & !demo")) {
            key = new byte[32];
            new SecureRandom().nextBytes(key);
        } else {
            key = Base64.getDecoder().decode(secret);
            if (key.length < 32) {
                throw new IllegalArgumentException("JWT_SECRET 需要至少 32 字节随机数据的 Base64 编码");
            }
        }
        return NimbusJwtDecoder.withSecretKey(new SecretKeySpec(key, "HmacSHA256")).build();
    }

    @Bean
    SecurityFilterChain apiSecurity(HttpSecurity http, JsonMapper mapper) throws Exception {
        var unauthorized = (org.springframework.security.web.AuthenticationEntryPoint)
                (request, response, cause) -> {
                    response.setHeader("WWW-Authenticate", "Bearer");
                    reject(mapper, response, 401, "UNAUTHORIZED", "请登录或更新登录凭证");
                };
        return http
                .sessionManagement(session -> session.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
                .csrf(csrf -> csrf.disable()) // API 仅接受 Authorization 中的 Bearer 凭证
                .requestCache(cache -> cache.disable())
                .logout(logout -> logout.disable())
                .authorizeHttpRequests(auth -> auth.anyRequest().authenticated())
                .oauth2ResourceServer(oauth -> oauth.jwt(jwt -> {}).authenticationEntryPoint(unauthorized))
                .exceptionHandling(errors -> errors.authenticationEntryPoint(unauthorized)
                        .accessDeniedHandler((request, response, cause) ->
                                reject(mapper, response, 403, "FORBIDDEN", "无权访问")))
                .build();
    }

    private static void reject(JsonMapper mapper, HttpServletResponse response,
                               int status, String code, String message) throws IOException {
        response.setStatus(status);
        response.setContentType("application/json;charset=UTF-8");
        response.getWriter().write(mapper.writeValueAsString(ApiResponse.of(code, message, null)));
    }
}
