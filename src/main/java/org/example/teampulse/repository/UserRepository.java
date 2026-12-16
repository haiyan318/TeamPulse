package org.example.teampulse.repository;

import java.util.Optional;
import org.example.teampulse.domain.UserAccount;

public interface UserRepository {
    Optional<UserAccount> findByUsername(String username);
    Optional<UserAccount> findById(long id);
    long save(String username, String passwordHash);
    boolean updateAccess(long id, UserAccount.Role previousRole, UserAccount.Status previousStatus,
                         UserAccount.Role role, UserAccount.Status status);
}
