package org.example.teampulse.domain;

import java.time.LocalDateTime;

public record Membership(long id, long accountId, long teamId, String username,
                         String groupRole, LocalDateTime joinedAt, boolean active) {
    public boolean isLeader() {
        return active && "LEADER".equals(groupRole);
    }
}
