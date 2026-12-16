package org.example.teampulse.application.auth;

import java.util.Optional;
import org.example.teampulse.domain.UserAccount;
import org.example.teampulse.repository.UserRepository;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class AuthService {
    private final UserRepository users;
    private final PasswordEncoder encoder;
    private final JwtTokenProvider tokens;
    private final String missingAccountHash;

    public AuthService(UserRepository users, PasswordEncoder encoder, JwtTokenProvider tokens) {
        this.users = users;
        this.encoder = encoder;
        this.tokens = tokens;
        this.missingAccountHash = encoder.encode("placeholder");
    }

    public record Login(String token, AccountProfile user) {}

    public static class DuplicateName extends RuntimeException {}
    public static class InvalidCredentials extends RuntimeException {}

    @Transactional
    public AccountProfile register(String username, String password, String confirmation) {
        String name = validName(username);
        checkPassword(password);
        if (!password.equals(confirmation)) throw new IllegalArgumentException("两次密码不一致");
        try {
            long id = users.save(name, encoder.encode(password));
            return new AccountProfile(id, name, UserAccount.Role.STUDENT);
        } catch (DuplicateKeyException duplicate) {
            throw new DuplicateName();
        }
    }

    public Login login(String username, String password) {
        String name = validName(username);
        checkPassword(password);
        var account = users.findByUsername(name);
        if (account.isEmpty()) {
            encoder.matches(password, missingAccountHash);
            throw new InvalidCredentials();
        }
        var user = account.get();
        if (!user.verify(password, encoder) || !user.isActive()) throw new InvalidCredentials();
        var profile = AccountProfile.from(user);
        return new Login(tokens.issue(profile), profile);
    }

    public Optional<AccountProfile> loadProfile(long id) {
        return users.findById(id).filter(UserAccount::isActive).map(AccountProfile::from);
    }

    public Optional<AccountProfile> activeStudent(String username) {
        return users.findByUsername(validName(username)).filter(UserAccount::isActive)
                .filter(account -> account.role() == UserAccount.Role.STUDENT).map(AccountProfile::from);
    }

    public record ManagedAccount(long id, String username, UserAccount.Role role, UserAccount.Status status) {
        static ManagedAccount from(UserAccount account) {
            return new ManagedAccount(account.id(), account.username(), account.role(), account.status());
        }
    }

    public record AccessChange(UserAccount.Role previousRole, UserAccount.Status previousStatus,
                               UserAccount.Role role, UserAccount.Status status) {}
    public static class AccountMissing extends RuntimeException {}
    public static class AccountChanged extends RuntimeException {}

    public ManagedAccount lookup(AccountProfile operator, String username) {
        requireAdmin(operator);
        return users.findByUsername(validName(username)).map(ManagedAccount::from)
                .orElseThrow(AccountMissing::new);
    }

    @Transactional
    public ManagedAccount changeAccess(AccountProfile operator, long id, AccessChange change) {
        requireAdmin(operator);
        if (operator.id() == id) throw new IllegalArgumentException("请由另一位管理员维护自己的权限");
        if (change.previousRole() == null || change.previousStatus() == null
                || change.role() == null || change.status() == null) {
            throw new IllegalArgumentException("请提供变更前后的角色与状态");
        }
        var user = users.findById(id).orElseThrow(AccountMissing::new);
        if (!users.updateAccess(id, change.previousRole(), change.previousStatus(), change.role(), change.status())) {
            throw new AccountChanged();
        }
        return new ManagedAccount(id, user.username(), change.role(), change.status());
    }

    private static void requireAdmin(AccountProfile operator) {
        if (operator == null || operator.role() != UserAccount.Role.ADMIN) {
            throw new org.springframework.security.access.AccessDeniedException("无权维护账号");
        }
    }

    private static String validName(String value) {
        if (value == null || value.isBlank()) throw new IllegalArgumentException("请输入用户名");
        String name = value.strip();
        if (name.codePointCount(0, name.length()) > 64 || name.codePoints().anyMatch(Character::isISOControl)) {
            throw new IllegalArgumentException("用户名最多 64 个字符，不能包含控制字符");
        }
        return name;
    }

    private static void checkPassword(String value) {
        if (value == null || value.isBlank()) throw new IllegalArgumentException("请输入密码");
        if (value.getBytes(java.nio.charset.StandardCharsets.UTF_8).length > 72) {
            throw new IllegalArgumentException("密码的 UTF-8 长度不能超过 72 字节");
        }
    }
}
