package org.example.teampulse.infrastructure;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Optional;
import org.example.teampulse.domain.Membership;
import org.example.teampulse.domain.Team;
import org.example.teampulse.repository.MembershipRepository;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.stereotype.Repository;

@Repository
class JdbcMembershipRepository implements MembershipRepository {
    private final CollaborationJdbc db;

    JdbcMembershipRepository(CollaborationJdbc db) {
        this.db = db;
    }

    private static final RowMapper<Team> TEAM = (rs, row) -> new Team(rs.getLong("id"),
            rs.getLong("project_id"), rs.getString("name"), rs.getObject("leader_id", Long.class),
            rs.getLong("version"), List.of());

    private Team roster(Team t) {
        var members = db.jdbc.query("""
                SELECT m.*,u.username,u.role,u.status FROM membership m
                JOIN user_account u ON u.id=m.account_id
                WHERE m.team_id=? AND m.left_at IS NULL ORDER BY m.id
                """, (rs, row) -> new Membership(rs.getLong("id"), rs.getLong("account_id"), t.id(),
                rs.getString("username"), rs.getString("group_role"), rs.getObject("joined_at", LocalDateTime.class),
                "STUDENT".equals(rs.getString("role")) && "ACTIVE".equals(rs.getString("status"))), t.id());
        return new Team(t.id(), t.projectId(), t.name(), t.leaderId(), t.version(), members);
    }

    @Override
    public List<Team> teams(long projectId, Long participant, long offset, int limit) {
        List<Team> rows = participant == null
                ? db.jdbc.query("SELECT * FROM team WHERE project_id=? ORDER BY id DESC LIMIT ? OFFSET ?",
                    TEAM, projectId, limit, offset)
                : db.jdbc.query("""
                    SELECT t.* FROM team t JOIN membership m ON m.team_id=t.id
                    WHERE t.project_id=? AND m.account_id=? AND m.left_at IS NULL
                    ORDER BY t.id DESC LIMIT ? OFFSET ?
                    """, TEAM, projectId, participant, limit, offset);
        return rows.stream().map(this::roster).toList();
    }

    @Override
    public Optional<Team> team(long projectId, long id) {
        return db.jdbc.query("SELECT * FROM team WHERE project_id=? AND id=?", TEAM, projectId, id)
                .stream().findFirst().map(this::roster);
    }

    @Override
    public long create(long projectId, String name) {
        return db.insert("INSERT INTO team(project_id,name) VALUES (?,?)", projectId, name);
    }

    @Override
    public long add(long teamId, long accountId) {
        return db.insert("INSERT INTO membership(team_id,account_id) VALUES (?,?)", teamId, accountId);
    }

    @Override
    public boolean deactivate(long teamId, long memberId) {
        return db.jdbc.update("""
                UPDATE membership SET left_at=CURRENT_TIMESTAMP(6),group_role='MEMBER'
                WHERE team_id=? AND id=? AND left_at IS NULL
                """, teamId, memberId) == 1;
    }

    @Override
    public boolean change(long teamId, long version, Long leaderId) {
        if (db.jdbc.update("UPDATE team SET leader_id=?,version=version+1 WHERE id=? AND version=?",
                leaderId, teamId, version) != 1) return false;
        db.jdbc.update("""
                UPDATE membership SET group_role=CASE WHEN id=? THEN 'LEADER' ELSE 'MEMBER' END
                WHERE team_id=? AND left_at IS NULL
                """, leaderId, teamId);
        return true;
    }
}
