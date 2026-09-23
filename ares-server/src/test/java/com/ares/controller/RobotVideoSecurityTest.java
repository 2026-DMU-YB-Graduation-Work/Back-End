package com.ares.controller;

import com.ares.config.SecurityConfig;
import com.ares.domain.dto.RobotResponseDto;
import com.ares.domain.entity.Robot;
import com.ares.domain.entity.User;
import com.ares.repository.UserRepository;
import com.ares.security.JwtFilter;
import com.ares.security.JwtProvider;
import com.ares.service.RobotService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.WebMvcTest;
import org.springframework.boot.test.mock.mockito.MockBean;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;

import java.util.Optional;
import java.util.List;

import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@WebMvcTest(RobotController.class)
@Import({SecurityConfig.class, JwtFilter.class})
class RobotVideoSecurityTest {

    private static final String VIDEO_URL = "http://192.168.0.31:5000/video_feed";

    @Autowired
    private MockMvc mockMvc;

    @MockBean
    private RobotService robotService;

    @MockBean
    private JwtProvider jwtProvider;

    @MockBean
    private UserRepository userRepository;

    @BeforeEach
    void setUpUsers() {
        when(jwtProvider.validate(anyString())).thenReturn(true);
        when(jwtProvider.getUsername("admin-token")).thenReturn("admin");
        when(jwtProvider.getUsername("operator-token")).thenReturn("operator");
        when(userRepository.findByUsername("admin")).thenReturn(Optional.of(approvedUser(
                "admin", User.Role.ADMIN)));
        when(userRepository.findByUsername("operator")).thenReturn(Optional.of(approvedUser(
                "operator", User.Role.OPERATOR)));
        Robot robot = Robot.builder()
                .id(1L)
                .robotKey("robot-01")
                .videoUrl(VIDEO_URL)
                .status(Robot.RobotStatus.ONLINE)
                .build();
        when(robotService.updateRobotVideoUrl("robot-01", VIDEO_URL))
                .thenReturn(new RobotResponseDto(robot));
        when(robotService.findAllRobots()).thenReturn(List.of(new RobotResponseDto(robot)));
        when(robotService.findRobotByKey("robot-01")).thenReturn(new RobotResponseDto(robot));
    }

    @Test
    void allowsAdministratorToPatchRobotVideoUrl() throws Exception {
        mockMvc.perform(videoPatch().header("Authorization", "Bearer admin-token"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.robot_key").value("robot-01"))
                .andExpect(jsonPath("$.video_url").value(VIDEO_URL));
    }

    @Test
    void rejectsOperatorPatchingRobotVideoUrl() throws Exception {
        mockMvc.perform(videoPatch().header("Authorization", "Bearer operator-token"))
                .andExpect(status().isForbidden());
    }

    @Test
    void rejectsUnauthenticatedVideoUrlPatch() throws Exception {
        mockMvc.perform(videoPatch())
                .andExpect(status().isForbidden());
    }

    @Test
    void administratorCanReadInternalVideoUrlForRobotManagement() throws Exception {
        mockMvc.perform(get("/api/robots")
                        .header("Authorization", "Bearer admin-token"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$[0].robot_key").value("robot-01"))
                .andExpect(jsonPath("$[0].video_url").value(VIDEO_URL));
    }

    @Test
    void operatorRobotListDoesNotExposeInternalVideoUrl() throws Exception {
        mockMvc.perform(get("/api/robots")
                        .header("Authorization", "Bearer operator-token"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$[0].robot_key").value("robot-01"))
                .andExpect(jsonPath("$[0].video_url").doesNotExist());
    }

    @Test
    void operatorSingleRobotDoesNotExposeInternalVideoUrl() throws Exception {
        mockMvc.perform(get("/api/robots/robot-01")
                        .header("Authorization", "Bearer operator-token"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.robot_key").value("robot-01"))
                .andExpect(jsonPath("$.video_url").doesNotExist());
    }

    private org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder videoPatch() {
        return patch("/api/robots/robot-01/video")
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"videoUrl\":\"" + VIDEO_URL + "\"}");
    }

    private User approvedUser(String username, User.Role role) {
        return User.builder()
                .username(username)
                .role(role)
                .status(User.UserStatus.APPROVED)
                .build();
    }
}
