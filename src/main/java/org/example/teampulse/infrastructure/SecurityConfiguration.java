package org.example.teampulse.infrastructure;

import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.security.SecureRandom;
import java.util.Base64;
import javax.crypto.spec.SecretKeySpec;
import javax.crypto.SecretKey;
import com.nimbusds.jose.jwk.source.ImmutableSecret;
import org.example.teampulse.application.auth.AuthService;
import org.example.teampulse.application.auth.JwtTokenProvider;
import org.springframework.http.HttpMethod;
import org.springframework.security.authentication.BadCredentialsException;
import org.springframework.security.core.AuthenticationException;
import org.springframework.dao.DataAccessException;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.security.oauth2.jwt.JwtEncoder;
import org.springframework.security.oauth2.jwt.NimbusJwtEncoder;
import org.springframework.security.oauth2.jwt.JwtValidators;
import org.springframework.security.oauth2.jwt.JwtTimestampValidator;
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
    private static final class AccountStoreUnavailable extends AuthenticationException {
        AccountStoreUnavailable(DataAccessException cause) {
            super("账号服务暂时不可用", cause);
        }
    }

    @Bean
    SecretKey jwtKey(@Value("${teampulse.jwt.secret}") String secret, Environment env) {
        byte[] key;
        if (secret.isBlank() && env.matchesProfiles("(dev | test) & !demo")) {
            key = new byte[32];
            new SecureRandom().nextBytes(key);
        } else {
            key = Base64.getDecoder().decode(secret);
            if (key.length < 32) {
                throw new IllegalArgumentException("JWT_SECRET 需要至少 32 字节随机数据的 Base64 编码");
            }
        }
        return new SecretKeySpec(key, "HmacSHA256");
    }

    @Bean
    JwtDecoder jwtDecoder(SecretKey key) {
        var decoder = NimbusJwtDecoder.withSecretKey(key).build();
        decoder.setJwtValidator(JwtValidators.createDefaultWithValidators(
                new org.springframework.security.oauth2.jwt.JwtIssuerValidator(JwtTokenProvider.ISSUER),
                new JwtTimestampValidator(java.time.Duration.ZERO)));
        return decoder;
    }

    @Bean
    JwtEncoder jwtEncoder(SecretKey key) {
        return new NimbusJwtEncoder(new ImmutableSecret<>(key));
    }

    @Bean
    PasswordEncoder passwordEncoder() {
        return new BCryptPasswordEncoder();
    }

    @Bean
    SecurityFilterChain apiSecurity(HttpSecurity http, JsonMapper mapper, AuthService authService) throws Exception {
        var unauthorized = (org.springframework.security.web.AuthenticationEntryPoint)
                (request, response, cause) -> {
                    if (cause instanceof AccountStoreUnavailable) {
                        reject(mapper, response, 503, "AUTH_UNAVAILABLE", "账号服务暂时不可用，请稍后重试");
                        return;
                    }
                    response.setHeader("WWW-Authenticate", "Bearer");
                    reject(mapper, response, 401, "UNAUTHORIZED", "请登录或更新登录凭证");
                };
        return http
                .sessionManagement(session -> session.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
                .csrf(csrf -> csrf.disable()) // API 仅接受 Authorization 中的 Bearer 凭证
                .requestCache(cache -> cache.disable())
                .logout(logout -> logout.disable())
                .authorizeHttpRequests(auth -> auth
                        .requestMatchers(HttpMethod.POST, "/auth/register", "/auth/login").permitAll()
                        .requestMatchers("/admin/**").hasRole("ADMIN")
                        .anyRequest().authenticated())
                .oauth2ResourceServer(oauth -> oauth.jwt(jwt -> jwt.jwtAuthenticationConverter(token -> {
                    long id;
                    try {
                        id = Long.parseLong(token.getSubject());
                    } catch (NumberFormatException invalid) {
                        throw new BadCredentialsException("无效账号");
                    }
                    try {
                        var profile = authService.loadProfile(id)
                                .filter(user -> user.role().name().equals(token.getClaimAsString("role")))
                                .orElseThrow(() -> new BadCredentialsException("账号状态或角色已变化"));
                        return UsernamePasswordAuthenticationToken.authenticated(profile, null,
                                java.util.List.of(new SimpleGrantedAuthority("ROLE_" + profile.role())));
                    } catch (DataAccessException unavailable) {
                        throw new AccountStoreUnavailable(unavailable);
                    }
                })).authenticationEntryPoint(unauthorized))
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
