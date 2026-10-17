package com.ares.config;

import com.ares.time.StorageTime;
import java.nio.charset.StandardCharsets;

import com.ares.domain.entity.User;
import com.ares.domain.entity.User.UserStatus;
import com.ares.repository.UserRepository;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.boot.CommandLineRunner;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Component;


@Component
@RequiredArgsConstructor
@Slf4j
public class DataInitializer implements CommandLineRunner {

    private final UserRepository userRepository;
    private final PasswordEncoder passwordEncoder;

    @Value("${ares.bootstrap-admin.username:}")
    private String bootstrapAdminUsername;

    @Value("${ares.bootstrap-admin.password:}")
    private String bootstrapAdminPassword;

    @Override
    public void run(String... args) throws Exception {
        if (bootstrapAdminUsername.isBlank() || bootstrapAdminPassword.isBlank()) {
            log.info("초기 관리자 생성을 건너뜁니다. ARES_ADMIN_USERNAME/PASSWORD가 설정되지 않았습니다.");
            return;
        }
        if (bootstrapAdminPassword.length() < 12) {
            throw new IllegalStateException("ARES_ADMIN_PASSWORD는 12자 이상이어야 합니다.");
        }

        if (bootstrapAdminPassword.getBytes(StandardCharsets.UTF_8).length > 72) {
            throw new IllegalStateException("ARES_ADMIN_PASSWORD는 UTF-8 기준 72바이트 이하여야 합니다.");
        }

        if (userRepository.existsByUsername(bootstrapAdminUsername)) {
            log.info("초기 관리자 계정이 이미 존재하여 변경하지 않습니다: {}", bootstrapAdminUsername);
            return;
        }

        User adminUser = User.builder()
                        .username(bootstrapAdminUsername)
                        .password(passwordEncoder.encode(bootstrapAdminPassword))
                        .name("System Administrator")
                        .role(User.Role.ADMIN)
                        .status(UserStatus.APPROVED)
                        .createdAt(StorageTime.now())
                        .approvedAt(StorageTime.now())
                        .build();
        userRepository.saveAndFlush(adminUser);
        log.info("초기 관리자 계정을 생성했습니다: {}", bootstrapAdminUsername);
    }
}
