package com.ares.service;

import com.ares.time.StorageTime;
import java.nio.charset.StandardCharsets;

import com.ares.domain.dto.AuthDto;
import com.ares.domain.entity.User;
import com.ares.repository.UserRepository;
import com.ares.security.JwtProvider;
import com.ares.security.LoginAttemptGuard;
import lombok.RequiredArgsConstructor;
import org.springframework.context.annotation.Profile;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.dao.DataIntegrityViolationException;
import com.ares.domain.entity.User.UserStatus;


@Service
@RequiredArgsConstructor

@Profile("!test")
public class AuthService {

    // 존재하지 않는 계정도 BCrypt 연산을 수행해 사용자 존재 여부가 응답 시간으로 드러나지 않게 한다.
    private static final String DUMMY_PASSWORD_HASH =
            "$2b$10$ppfvWvONp8rdNuX4k103g.nZhOBlbfejCOchfYA4PnTukeyFVPeUa";

    private static final int MAX_PASSWORD_BYTES = 72;

    private final UserRepository userRepository;
    private final PasswordEncoder passwordEncoder;
    private final JwtProvider jwtProvider;
    private final LoginAttemptGuard loginAttemptGuard;

    /** 로그인 */
    public AuthDto.LoginResponse login(AuthDto.LoginRequest req, String clientKey) {
        if (req == null || isBlank(req.getUsername()) || isBlank(req.getPassword())) {
            throw new IllegalArgumentException("아이디와 비밀번호를 입력해주세요.");
        }
        validatePasswordBytes(req.getPassword());
        String normalizedUsername = req.getUsername().trim();
        if (normalizedUsername.length() < 3 || normalizedUsername.length() > 50) {
            throw new IllegalArgumentException("아이디 또는 비밀번호가 올바르지 않습니다.");
        }
        String attemptKey = clientKey + ":" + normalizedUsername.toLowerCase();
        loginAttemptGuard.checkAllowed(attemptKey);
        User user = userRepository.findByUsername(normalizedUsername).orElse(null);
        String passwordHash = user == null ? DUMMY_PASSWORD_HASH : user.getPassword();
        boolean passwordMatches = passwordEncoder.matches(req.getPassword(), passwordHash);

        if (user == null || !passwordMatches) {
            loginAttemptGuard.recordFailure(attemptKey);
            throw new IllegalArgumentException("아이디 또는 비밀번호가 올바르지 않습니다.");
        }

        loginAttemptGuard.recordSuccess(attemptKey);
        if (user.getStatus() == UserStatus.PENDING) {
            throw new IllegalArgumentException("시스템 관리자의 가입 승인을 대기 중입니다.");
        } else if (user.getStatus() == UserStatus.REJECTED) {
            throw new IllegalArgumentException("가입 신청이 거절된 계정입니다. 관리자에게 문의하세요.");
        }
        String token = jwtProvider.generate(user.getUsername(), user.getRole().name());

        return AuthDto.LoginResponse.builder()
                .token(token)
                .userId(user.getId())
                .username(user.getUsername())
                .role(user.getRole().name())
                .expiresIn(jwtProvider.getExpirationMs())
                .build();
    }

    /** 회원가입 */
    public void register(AuthDto.RegisterRequest req) {
        if (req == null || isBlank(req.getUsername()) || isBlank(req.getPassword()) || isBlank(req.getName())) {
            throw new IllegalArgumentException("아이디, 비밀번호, 이름을 입력해주세요.");
        }
        String username = req.getUsername().trim();
        if (username.length() < 3 || username.length() > 50) {
            throw new IllegalArgumentException("아이디는 3~50자로 입력해주세요.");
        }
        if (req.getPassword().length() < 8) {
            throw new IllegalArgumentException("비밀번호는 8자 이상, UTF-8 기준 72바이트 이하로 입력해주세요.");
        }
        validatePasswordBytes(req.getPassword());
        if (!req.getPassword().equals(req.getPasswordCheck())) {
            throw new IllegalArgumentException("비밀번호 확인이 일치하지 않습니다.");
        }
        String name = req.getName().trim();
        if (name.length() > 100) {
            throw new IllegalArgumentException("이름은 100자 이하로 입력해주세요.");
        }
        String phone = isBlank(req.getPhone()) ? null : req.getPhone().trim();
        if (phone != null && !phone.matches("^[0-9+() -]{7,30}$")) {
            throw new IllegalArgumentException("올바른 전화번호를 입력해주세요.");
        }
        if (userRepository.existsByUsername(username)) {
            throw new IllegalArgumentException("이미 존재하는 계정입니다: " + username);
        }

        try {
            userRepository.saveAndFlush(User.builder()
                    .username(username)
                    .password(passwordEncoder.encode(req.getPassword()))
                    .name(name)
                    .phone(phone)
                    // 공개 회원가입으로 관리자 권한을 요청할 수 없게 한다.
                    .role(User.Role.OPERATOR)
                    .status(UserStatus.PENDING)
                    .createdAt(StorageTime.now())
                    .build());
        } catch (DataIntegrityViolationException exception) {
            throw new IllegalArgumentException("이미 존재하는 계정입니다: " + username);
        }
    }

    private void validatePasswordBytes(String password) {
        // BCrypt ignores bytes after the first 72; never authenticate a truncated input.
        if (password.getBytes(StandardCharsets.UTF_8).length > MAX_PASSWORD_BYTES) {
            throw new IllegalArgumentException("비밀번호는 UTF-8 기준 72바이트 이하여야 합니다. 기존 긴 비밀번호는 관리자에게 재설정을 요청해주세요.");
        }
    }

    private boolean isBlank(String value) {
        return value == null || value.isBlank();
    }
}
