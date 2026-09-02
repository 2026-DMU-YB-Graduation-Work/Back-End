package com.ares.controller;

import com.ares.service.VideoStreamService;
import com.ares.service.ResourceAccessService;
import com.ares.security.JwtProvider;
import com.ares.repository.UserRepository;
import com.ares.domain.entity.User;
import lombok.RequiredArgsConstructor;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.servlet.mvc.method.annotation.StreamingResponseBody;
import org.springframework.security.core.Authentication;
import org.springframework.web.server.ResponseStatusException;
import org.springframework.http.HttpStatus;
import java.io.IOException;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.security.access.AccessDeniedException;

@RestController
@RequestMapping("/api/video")
@RequiredArgsConstructor
public class VideoStreamController {

    private final VideoStreamService videoStreamService;
    private final ResourceAccessService resourceAccessService;
    private final JwtProvider jwtProvider;
    private final UserRepository userRepository;

    @GetMapping(value = "/{robotKey}", produces = "multipart/x-mixed-replace;boundary=frame")
    public ResponseEntity<StreamingResponseBody> stream(
            @PathVariable String robotKey, Authentication authentication,
            HttpServletRequest request) {
        resourceAccessService.requireRobotAccess(authentication, robotKey);
        String bearerToken = bearerToken(request);
        reauthorize(authentication, robotKey, bearerToken);
        final VideoStreamService.PreparedVideoStream prepared;
        try {
            prepared = videoStreamService.prepare(robotKey);
        } catch (IllegalArgumentException exception) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, exception.getMessage(), exception);
        } catch (IOException exception) {
            throw new ResponseStatusException(HttpStatus.BAD_GATEWAY,
                    "로봇 영상 서버에 연결할 수 없습니다.", exception);
        }
        StreamingResponseBody body = output -> {
            try (prepared) {
                prepared.transferTo(output,
                        () -> reauthorize(authentication, robotKey, bearerToken));
            }
        };
        return ResponseEntity.ok()
                .contentType(MediaType.parseMediaType("multipart/x-mixed-replace;boundary=frame"))
                .header("Cache-Control", "no-store, no-cache, must-revalidate")
                .body(body);
    }

    private String bearerToken(HttpServletRequest request) {
        String header = request == null ? null : request.getHeader("Authorization");
        if (header == null || !header.startsWith("Bearer ")) {
            throw new AccessDeniedException("영상 스트림 인증 토큰이 필요합니다.");
        }
        return header.substring(7);
    }

    private void reauthorize(Authentication authentication, String robotKey, String token) {
        if (!jwtProvider.validate(token)) {
            throw new AccessDeniedException("영상 스트림 인증이 만료되었습니다.");
        }
        String username = authentication == null ? null : authentication.getName();
        User user = username == null ? null : userRepository.findByUsername(username).orElse(null);
        if (user == null || user.getStatus() != User.UserStatus.APPROVED) {
            throw new AccessDeniedException("승인된 사용자만 영상을 볼 수 있습니다.");
        }
        resourceAccessService.requireRobotAccess(authentication, robotKey);
    }
}
