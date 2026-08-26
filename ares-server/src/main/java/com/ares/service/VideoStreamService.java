package com.ares.service;

import com.ares.domain.entity.Robot;
import com.ares.repository.RobotRepository;
import lombok.RequiredArgsConstructor;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URI;
import java.util.Arrays;
import java.util.Set;
import java.util.stream.Collectors;
import jakarta.annotation.PostConstruct;

@Service
@RequiredArgsConstructor
public class VideoStreamService {

    private static final int BUFFER_SIZE = 16 * 1024;

    private final RobotRepository robotRepository;

    @Value("${ares.video.access-key}")
    private String accessKey;

    @Value("${ares.video.allowed-hosts}")
    private String allowedHosts;

    @PostConstruct
    void validateConfiguration() {
        if (accessKey == null || accessKey.length() < 32) {
            throw new IllegalStateException("ARES_VIDEO_ACCESS_KEY는 32자 이상이어야 합니다.");
        }
        if (allowedHosts == null || allowedHosts.isBlank()) {
            throw new IllegalStateException("ARES_VIDEO_ALLOWED_HOSTS를 설정해야 합니다.");
        }
    }

    public void proxy(String robotKey, OutputStream output) throws IOException {
        Robot robot = robotRepository.findByRobotKey(robotKey)
                .orElseThrow(() -> new IllegalArgumentException("존재하지 않는 로봇입니다."));

        URI videoUri = URI.create(robot.getVideoUrl());
        Set<String> hosts = Arrays.stream(allowedHosts.split(","))
                .map(String::trim)
                .filter(value -> !value.isEmpty())
                .collect(Collectors.toUnmodifiableSet());
        if (!hosts.contains(videoUri.getHost())) {
            throw new IOException("허용되지 않은 로봇 영상 호스트입니다.");
        }

        HttpURLConnection connection = (HttpURLConnection) videoUri.toURL().openConnection();
        connection.setInstanceFollowRedirects(false);
        connection.setConnectTimeout(5_000);
        connection.setReadTimeout(15_000);
        connection.setRequestProperty("X-Ares-Video-Key", accessKey);
        connection.setRequestProperty("Accept", "multipart/x-mixed-replace");

        try {
            int status = connection.getResponseCode();
            if (status != HttpURLConnection.HTTP_OK) {
                throw new IOException("로봇 영상 서버 응답 오류: HTTP " + status);
            }
            try (InputStream input = connection.getInputStream()) {
                byte[] buffer = new byte[BUFFER_SIZE];
                int read;
                while ((read = input.read(buffer)) >= 0) {
                    output.write(buffer, 0, read);
                    output.flush();
                }
            }
        } finally {
            connection.disconnect();
        }
    }
}
