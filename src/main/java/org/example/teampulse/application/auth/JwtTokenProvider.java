package org.example.teampulse.application.auth;

import java.time.Duration;
import java.time.Instant;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.security.oauth2.jose.jws.MacAlgorithm;
import org.springframework.security.oauth2.jwt.*;
import org.springframework.stereotype.Service;

@Service
public class JwtTokenProvider {
    public static final String ISSUER = "TeamPulse";
    private final JwtEncoder encoder;
    private final Duration lifetime;

    public JwtTokenProvider(JwtEncoder encoder, @Value("${teampulse.jwt.expire-minutes}") long expireMinutes) {
        if (expireMinutes <= 0) throw new IllegalArgumentException("JWT 有效期须为正数");
        this.encoder = encoder;
        this.lifetime = Duration.ofMinutes(expireMinutes);
    }

    public String issue(AccountProfile account) {
        var now = Instant.now();
        var claims = JwtClaimsSet.builder().issuer(ISSUER).subject(Long.toString(account.id()))
                .issuedAt(now).expiresAt(now.plus(lifetime)).claim("role", account.role().name()).build();
        var header = JwsHeader.with(MacAlgorithm.HS256).build();
        return encoder.encode(JwtEncoderParameters.from(header, claims)).getTokenValue();
    }
}
