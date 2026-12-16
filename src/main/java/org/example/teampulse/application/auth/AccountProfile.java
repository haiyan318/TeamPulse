package org.example.teampulse.application.auth;

import org.example.teampulse.domain.UserAccount;

public record AccountProfile(long id, String username, UserAccount.Role role) {
    static AccountProfile from(UserAccount account) {
        return new AccountProfile(account.id(), account.username(), account.role());
    }
}
