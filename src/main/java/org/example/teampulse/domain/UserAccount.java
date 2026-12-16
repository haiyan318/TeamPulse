package org.example.teampulse.domain;

import com.fasterxml.jackson.annotation.JsonIgnore;
import org.springframework.security.crypto.password.PasswordEncoder;

public record UserAccount(long id, String username, @JsonIgnore String passwordHash, Role role, Status status) {
    public enum Role { STUDENT, TEACHER, ADMIN }
    public enum Status { ACTIVE, DISABLED }

    public boolean isActive() {
        return status == Status.ACTIVE;
    }

    public boolean verify(String raw, PasswordEncoder encoder) {
        return encoder.matches(raw, passwordHash);
    }

    @Override
    public String toString() {
        return "UserAccount[id=" + id + ", role=" + role + ", status=" + status + "]";
    }
}
