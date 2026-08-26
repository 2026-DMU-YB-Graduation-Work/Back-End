package com.ares.controller;

import com.ares.domain.dto.AuthDto;
import com.ares.service.AuthService;
import com.ares.security.LoginAttemptGuard;
import lombok.RequiredArgsConstructor;
import org.springframework.context.annotation.Profile;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;
import jakarta.servlet.http.HttpServletRequest;

import java.util.Map;

@RestController
@RequestMapping("/api/auth")
@RequiredArgsConstructor
@Profile("!test")
public class AuthController {

    private final AuthService authService;
    private final LoginAttemptGuard loginAttemptGuard;

    /** POST /api/auth/login */
    @PostMapping("/login")
    public ResponseEntity<?> login(@RequestBody AuthDto.LoginRequest req, HttpServletRequest request) {
        try {
            return ResponseEntity.ok(authService.login(req, request.getRemoteAddr()));
        } catch (IllegalArgumentException e) {
            return ResponseEntity.status(401).body(Map.of("error", e.getMessage()));
        }
    }

    /** POST /api/auth/register */
    @PostMapping("/register")
    public ResponseEntity<?> register(@RequestBody AuthDto.RegisterRequest req, HttpServletRequest request) {
        String attemptKey = "register:" + request.getRemoteAddr();
        try {
            loginAttemptGuard.checkAllowed(attemptKey);
            authService.register(req);
            loginAttemptGuard.recordSuccess(attemptKey);
            return ResponseEntity.ok(Map.of("message", "회원가입 신청 성공! 시스템 관리자의 승인 후 로그인이 가능합니다."));
        } catch (IllegalArgumentException e) {
            loginAttemptGuard.recordFailure(attemptKey);
            return ResponseEntity.badRequest().body(Map.of("error", e.getMessage()));
        }

    }
}
