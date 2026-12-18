package org.example.teampulse.domain;

import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.stream.Collectors;

public record Team(long id, long projectId, String name, Long leaderId, long version, List<Membership> members) {
    public Set<Long> activeMemberIds() {
        return members.stream().filter(Membership::active).map(Membership::id).collect(Collectors.toCollection(HashSet::new));
    }

    public boolean isLeader(long accountId) {
        return members.stream().anyMatch(m -> m.accountId() == accountId && m.isLeader());
    }
}
