package org.example.teampulse.infrastructure;

import com.fasterxml.jackson.annotation.JsonFormat;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.OffsetDateTime;
import java.time.ZonedDateTime;
import java.util.TimeZone;
import org.springframework.boot.jackson.autoconfigure.JsonMapperBuilderCustomizer;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

@Configuration(proxyBeanMethods = false)
class TimeConfiguration {
    @Bean
    JsonMapperBuilderCustomizer apiTimeFormat() {
        var format = JsonFormat.Value.forPattern("yyyy-MM-dd HH:mm:ss")
                .withTimeZone(TimeZone.getTimeZone("Asia/Shanghai"));
        return builder -> {
            for (var type : new Class<?>[]{LocalDateTime.class, Instant.class, OffsetDateTime.class, ZonedDateTime.class}) {
                builder.withConfigOverride(type, config -> config.setFormat(format));
            }
        };
    }
}
