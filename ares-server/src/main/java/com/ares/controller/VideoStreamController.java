package com.ares.controller;

import com.ares.service.VideoStreamService;
import com.ares.service.ResourceAccessService;
import lombok.RequiredArgsConstructor;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.servlet.mvc.method.annotation.StreamingResponseBody;
import org.springframework.security.core.Authentication;

@RestController
@RequestMapping("/api/video")
@RequiredArgsConstructor
public class VideoStreamController {

    private final VideoStreamService videoStreamService;
    private final ResourceAccessService resourceAccessService;

    @GetMapping(value = "/{robotKey}", produces = "multipart/x-mixed-replace;boundary=frame")
    public ResponseEntity<StreamingResponseBody> stream(
            @PathVariable String robotKey, Authentication authentication) {
        resourceAccessService.requireRobotAccess(authentication, robotKey);
        StreamingResponseBody body = output -> videoStreamService.proxy(robotKey, output);
        return ResponseEntity.ok()
                .contentType(MediaType.parseMediaType("multipart/x-mixed-replace;boundary=frame"))
                .header("Cache-Control", "no-store, no-cache, must-revalidate")
                .body(body);
    }
}
