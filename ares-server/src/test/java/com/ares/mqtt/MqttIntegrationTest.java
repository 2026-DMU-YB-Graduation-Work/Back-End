package com.ares.mqtt;

import com.ares.config.MqttConfig;
import com.ares.repository.*;
import com.ares.service.SensorService;
import com.ares.service.SurvivorService;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.mock.mockito.MockBean;
import org.springframework.test.context.ActiveProfiles;

import java.util.HashMap;
import java.util.Map;

@SpringBootTest
//        (classes = {
//        MqttConfig.class,
//        MqttPublisher.class,
//        MqttSubscriber.class,
//        ObjectMapper.class
//})
@ActiveProfiles("test")
class MqttIntegrationTest {
    @MockBean
    private MissionRepository missionRepository;

    @MockBean
    private SensorLogRepository sensorLogRepository;

    @MockBean
    private RobotRepository robotRepository;
    @MockBean
    private SurvivorMarkRepository survivorMarkRepository;
    @MockBean
    private UserRepository userRepository;

    @Autowired
    private MqttPublisher mqttPublisher;


    @MockBean
    private SensorService sensorService;
    @MockBean
    private SurvivorService survivorService;


    @Test
    void mqtt_test() throws Exception {
        System.out.println("=== MQTT 테스트 시작 ===");

        String robotId = "ARES-TEST";
        Map<String, String> command = new HashMap<>();
        command.put("action", "forward");

        System.out.println("메시지 발행 시도: " + command);
        mqttPublisher.publish(robotId, command);

        System.out.println("메시지 발행 완료, 2초간 대기합니다...");
        Thread.sleep(2000000);

        System.out.println("=== MQTT 테스트 종료 ===");
    }

}