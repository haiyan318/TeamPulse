package org.example.teampulse.infrastructure;

import java.util.Objects;
import java.util.Optional;
import org.example.teampulse.domain.UserAccount;
import org.example.teampulse.repository.UserRepository;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.jdbc.support.GeneratedKeyHolder;
import org.springframework.stereotype.Repository;

@Repository
class JdbcUserRepository implements UserRepository {
    private static final String SELECT = "SELECT id, username, password_hash, role, status FROM user_account ";
    private static final RowMapper<UserAccount> ROW = (rs, n) -> new UserAccount(
            rs.getLong("id"), rs.getString("username"), rs.getString("password_hash"),
            UserAccount.Role.valueOf(rs.getString("role")), UserAccount.Status.valueOf(rs.getString("status")));

    private final JdbcTemplate jdbc;

    JdbcUserRepository(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    @Override
    public Optional<UserAccount> findByUsername(String username) {
        return jdbc.query(SELECT + "WHERE username = ?", ROW, username).stream().findFirst();
    }

    @Override
    public Optional<UserAccount> findById(long id) {
        return jdbc.query(SELECT + "WHERE id = ?", ROW, id).stream().findFirst();
    }

    @Override
    public boolean updateAccess(long id, UserAccount.Role previousRole, UserAccount.Status previousStatus,
                                UserAccount.Role role, UserAccount.Status status) {
        return jdbc.update("""
                UPDATE user_account SET role = ?, status = ?
                WHERE id = ? AND role = ? AND status = ?
                """, role.name(), status.name(), id, previousRole.name(), previousStatus.name()) == 1;
    }

    @Override
    public long save(String username, String passwordHash) {
        var keys = new GeneratedKeyHolder();
        jdbc.update(connection -> {
            var statement = connection.prepareStatement(
                    "INSERT INTO user_account (username, password_hash, role) VALUES (?, ?, 'STUDENT')",
                    new String[]{"id"});
            statement.setString(1, username);
            statement.setString(2, passwordHash);
            return statement;
        }, keys);
        return Objects.requireNonNull(keys.getKey()).longValue();
    }
}
