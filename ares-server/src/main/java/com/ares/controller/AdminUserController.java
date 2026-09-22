package com.ares.controller;

import com.ares.time.StorageTime;

import com.ares.domain.entity.User;
import com.ares.domain.entity.User.UserStatus;
import com.ares.repository.UserRepository;
import lombok.RequiredArgsConstructor;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;

@RestController
@RequestMapping("/api/admin/users")
@RequiredArgsConstructor
public class AdminUserController {
    private final UserRepository userRepository;

    @GetMapping
    public List<AdminUserResponse> getAllUsers() {
        return userRepository.findAll().stream().map(AdminUserResponse::from).toList();
    }

    @PostMapping("/{userId}/approve")
    @Transactional
    public ResponseEntity<?> approveUser(@PathVariable Long userId) {
        User user = userRepository.findByIdForUpdate(userId).orElse(null);
        if (user == null) return ResponseEntity.notFound().build();
        if (user.getStatus() != UserStatus.PENDING) {
            return ResponseEntity.status(409).body(Map.of("error", "승인 대기 계정만 승인할 수 있습니다."));
        }
        user.setStatus(UserStatus.APPROVED);
        user.setApprovedAt(StorageTime.now());
        user.setRejectionReason(null);
        userRepository.save(user);
        return ResponseEntity.ok(Map.of("message", user.getUsername() + " 계정이 승인되었습니다."));
    }

    @PostMapping("/{userId}/reject")
    @Transactional
    public ResponseEntity<?> rejectUser(@PathVariable Long userId, @RequestBody RejectRequest request) {
        User user = userRepository.findByIdForUpdate(userId).orElse(null);
        if (user == null) return ResponseEntity.notFound().build();
        if (user.getRole() == User.Role.ADMIN || user.getStatus() != UserStatus.PENDING) {
            return ResponseEntity.status(409).body(Map.of("error", "승인 대기 중인 현장 계정만 거절할 수 있습니다."));
        }
        if (request == null || request.reason() == null || request.reason().isBlank()) {
            return ResponseEntity.badRequest().body(Map.of("error", "거절 사유를 입력해주세요."));
        }
        String reason = request.reason().trim();
        if (reason.length() > 500) {
            return ResponseEntity.badRequest().body(Map.of("error", "거절 사유는 500자 이하로 입력해주세요."));
        }
        user.setStatus(UserStatus.REJECTED);
        user.setRejectionReason(reason);
        user.setApprovedAt(null);
        userRepository.save(user);
        return ResponseEntity.ok(Map.of("message", "가입 신청이 거절되었습니다."));
    }

    public record RejectRequest(String reason) {}

    public record AdminUserResponse(
            Long id,
            String username,
            String name,
            String phone,
            User.Role role,
            UserStatus status,
            LocalDateTime createdAt,
            LocalDateTime approvedAt,
            String rejectionReason
    ) {
        static AdminUserResponse from(User user) {
            return new AdminUserResponse(
                    user.getId(), user.getUsername(), user.getName(), user.getPhone(),
                    user.getRole(), user.getStatus(), user.getCreatedAt(), user.getApprovedAt(),
                    user.getRejectionReason()
            );
        }
    }
}
