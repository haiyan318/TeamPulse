package org.example.teampulse.domain;

import java.util.List;

public record Team(long id, long projectId, String name, Long leaderId, long version, List<Membership> members) {
    public boolean isLeader(long accountId) {
        return members.stream().anyMatch(m -> m.accountId() == accountId && m.isLeader());
    }
}
