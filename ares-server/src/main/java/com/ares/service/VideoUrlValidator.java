package com.ares.service;

import java.net.URI;
import java.net.URISyntaxException;
import java.util.Arrays;
import java.util.Set;
import java.util.stream.Collectors;

final class VideoUrlValidator {
    private VideoUrlValidator() {}

    static URI validate(String value, String allowedHosts) {
        if (value == null || value.isBlank() || value.trim().length() > 1000) {
            throw new IllegalArgumentException("올바른 로봇 영상 URL이 필요합니다.");
        }
        try {
            URI uri = new URI(value.trim());
            if (!("http".equalsIgnoreCase(uri.getScheme()) || "https".equalsIgnoreCase(uri.getScheme()))
                    || uri.getHost() == null || uri.getUserInfo() != null
                    || !"/video_feed".equals(uri.getPath()) || uri.getQuery() != null
                    || uri.getFragment() != null) {
                throw new IllegalArgumentException("영상 URL 형식이 허용되지 않습니다.");
            }
            Set<String> hosts = Arrays.stream(allowedHosts == null ? new String[0] : allowedHosts.split(","))
                    .map(String::trim).filter(host -> !host.isEmpty())
                    .collect(Collectors.toUnmodifiableSet());
            if (!hosts.contains(uri.getHost())) {
                throw new IllegalArgumentException("허용 목록에 등록된 영상 호스트가 아닙니다.");
            }
            return uri;
        } catch (URISyntaxException exception) {
            throw new IllegalArgumentException("올바른 영상 URL을 입력해주세요.", exception);
        }
    }
}
