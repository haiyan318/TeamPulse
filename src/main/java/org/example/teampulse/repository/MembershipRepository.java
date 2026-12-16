package org.example.teampulse.repository;

import java.util.List;
import java.util.Optional;
import org.example.teampulse.domain.Team;

public interface MembershipRepository {
    List<Team> teams(long projectId, Long participant, long offset, int limit);
    Optional<Team> team(long projectId, long id);
    long create(long projectId, String name);
    long add(long teamId, long accountId);
    boolean deactivate(long teamId, long memberId);
    boolean change(long teamId, long version, Long leaderId);
}
