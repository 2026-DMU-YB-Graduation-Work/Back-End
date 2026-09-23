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
        try (PreparedVideoStream stream = prepare(robotKey)) {
            stream.transferTo(output);
        }
    }

    public PreparedVideoStream prepare(String robotKey) throws IOException {
        Robot robot = robotRepository.findByRobotKey(robotKey)
                .orElseThrow(() -> new IllegalArgumentException("존재하지 않는 로봇입니다."));

        final URI videoUri;
        try {
            videoUri = VideoUrlValidator.validate(robot.getVideoUrl(), allowedHosts);
        } catch (IllegalArgumentException exception) {
            throw new IOException("허용되지 않은 로봇 영상 URL입니다.", exception);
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
            String contentType = connection.getHeaderField("Content-Type");
            if (contentType == null || !contentType.toLowerCase(java.util.Locale.ROOT)
                    .startsWith("multipart/x-mixed-replace")) {
                throw new IOException("로봇 영상 서버가 MJPEG multipart 응답을 반환하지 않았습니다.");
            }
            return new PreparedVideoStream(connection, connection.getInputStream());
        } catch (IOException | RuntimeException exception) {
            connection.disconnect();
            throw exception;
        }
    }

    public static final class PreparedVideoStream implements AutoCloseable {
        private final HttpURLConnection connection;
        private final InputStream input;

        private PreparedVideoStream(HttpURLConnection connection, InputStream input) {
            this.connection = connection;
            this.input = input;
        }

        public void transferTo(OutputStream output) throws IOException {
            transferTo(output, () -> {});
        }

        public void transferTo(OutputStream output, Runnable authorizationCheck) throws IOException {
            byte[] buffer = new byte[BUFFER_SIZE];
            int read;
            while (true) {
                try {
                    authorizationCheck.run();
                } catch (RuntimeException exception) {
                    throw new IOException("영상 스트림 권한이 만료되었습니다.", exception);
                }
                read = input.read(buffer);
                if (read < 0) break;
                output.write(buffer, 0, read);
                output.flush();
            }
        }

        @Override
        public void close() throws IOException {
            try {
                input.close();
            } finally {
                connection.disconnect();
            }
        }
    }
}
