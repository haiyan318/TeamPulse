package org.example.teampulse.api;

import org.example.teampulse.application.auth.AccountProfile;
import org.example.teampulse.application.auth.AuthService;
import org.springframework.dao.DataAccessException;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.transaction.CannotCreateTransactionException;
import org.springframework.web.bind.annotation.*;

@RestController
public class AuthController {
    private final AuthService auth;

    public AuthController(AuthService auth) {
        this.auth = auth;
    }

    public record Registration(String username, String password, String confirmPassword) {}
    public record Credentials(String username, String password) {}

    @PostMapping("/auth/register")
    @ResponseStatus(HttpStatus.CREATED)
    public ApiResponse<AccountProfile> register(@RequestBody Registration input) {
        var user = auth.register(input.username(), input.password(), input.confirmPassword());
        return ApiResponse.of("OK", "注册成功，请登录", user);
    }

    @PostMapping("/auth/login")
    public ApiResponse<AuthService.Login> login(@RequestBody Credentials input) {
        return ApiResponse.of("OK", "登录成功", auth.login(input.username(), input.password()));
    }

    @GetMapping("/auth/me")
    public ApiResponse<AccountProfile> me(@AuthenticationPrincipal AccountProfile profile) {
        return ApiResponse.of("OK", "当前账号", profile);
    }

    @PostMapping("/auth/logout")
    public ApiResponse<Void> logout() {
        return ApiResponse.of("OK", "请清除本地登录凭证", null);
    }

    @GetMapping("/admin/accounts")
    public ApiResponse<AuthService.ManagedAccount> account(@AuthenticationPrincipal AccountProfile operator,
                                                           @RequestParam(defaultValue = "") String username) {
        return ApiResponse.of("OK", "账号信息", auth.lookup(operator, username));
    }

    @PutMapping("/admin/accounts/{id}")
    public ApiResponse<AuthService.ManagedAccount> update(@AuthenticationPrincipal AccountProfile operator,
                                                          @PathVariable long id,
                                                          @RequestBody AuthService.AccessChange change) {
        return ApiResponse.of("OK", "权限已更新", auth.changeAccess(operator, id, change));
    }

    @ExceptionHandler(AuthService.AccountMissing.class)
    ResponseEntity<ApiResponse<Void>> missing() {
        return failure(404, "ACCOUNT_NOT_FOUND", "未找到该账号");
    }

    @ExceptionHandler(AuthService.AccountChanged.class)
    ResponseEntity<ApiResponse<Void>> changed() {
        return failure(409, "ACCOUNT_CHANGED", "账号已被修改，请重新查询");
    }

    @ExceptionHandler(AuthService.DuplicateName.class)
    ResponseEntity<ApiResponse<Void>> duplicate() {
        return failure(409, "USERNAME_TAKEN", "该用户名已被使用");
    }

    @ExceptionHandler(AuthService.InvalidCredentials.class)
    ResponseEntity<ApiResponse<Void>> rejected() {
        return failure(401, "INVALID_CREDENTIALS", "登录失败，请检查账号和密码或联系管理员");
    }

    @ExceptionHandler(IllegalArgumentException.class)
    ResponseEntity<ApiResponse<Void>> invalid(IllegalArgumentException error) {
        return failure(400, "INVALID_INPUT", error.getMessage());
    }

    @ExceptionHandler({HttpMessageNotReadableException.class, org.springframework.beans.TypeMismatchException.class})
    ResponseEntity<ApiResponse<Void>> malformed() {
        return failure(400, "INVALID_INPUT", "请检查请求格式");
    }

    @ExceptionHandler({DataAccessException.class, CannotCreateTransactionException.class})
    ResponseEntity<ApiResponse<Void>> unavailable() {
        return failure(503, "AUTH_UNAVAILABLE", "账号服务暂时不可用，请稍后重试");
    }

    private static ResponseEntity<ApiResponse<Void>> failure(int status, String code, String message) {
        return ResponseEntity.status(status).body(ApiResponse.of(code, message, null));
    }
}
