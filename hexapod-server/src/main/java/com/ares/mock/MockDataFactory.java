package com.ares.mock;

import com.ares.domain.dto.AlertDto;
import com.ares.domain.dto.SensorDataDto;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

import java.util.List;
import java.util.Random;

/**
 * 실제 라즈베리파이가 보내는 것과 동일한 형태의 DTO를 생성
 * 재난 현장 정찰 시뮬레이션:
 *   - 4개 웨이포인트를 순환하며 이동
 *   - 거리 센서는 랜덤 장애물 반영
 *   - 열화상/가스/소음은 노이즈 포함한 정상 범위 유지
 *   - survivorRate 가 임계값 초과 시 alert 이벤트 발생
 */
@Slf4j
@Component
public class MockDataFactory {

    private final Random random = new Random();

    // ── 정찰 웨이포인트 (서울 기준 소규모 구역) ──
    private static final List<double[]> WAYPOINTS = List.of(
            new double[]{37.50100, 127.00100},
            new double[]{37.50120, 127.00100},
            new double[]{37.50120, 127.00130},
            new double[]{37.50100, 127.00130}
    );

    // ── 상태 변수 (싱글톤이므로 스케줄러가 호출할 때마다 진행) ──
    private int waypointIndex = 0;
    private double currentLat = WAYPOINTS.get(0)[0];
    private double currentLng = WAYPOINTS.get(0)[1];
    private double heading = 0.0;
    private long tickCount = 0;

    // 이동 속도: 웨이포인트당 약 20틱 소요
    private static final double STEP = 0.000001;
    private static final int TICKS_PER_WAYPOINT = 20;

    /**
     * 매 틱마다 호출 — SensorDataDto 생성
     */
    public SensorDataDto nextSensorData(String robotId, Long missionId) {
        tickCount++;
        updatePosition();

        SensorDataDto dto = new SensorDataDto();
        dto.setRobotId(robotId);
        dto.setMissionId(missionId);
        dto.setTimestamp(System.currentTimeMillis());

        // 위치
        SensorDataDto.LocationPayload loc = new SensorDataDto.LocationPayload();
        loc.setLat(currentLat + gaussian(0.000002));
        loc.setLng(currentLng + gaussian(0.000002));
        loc.setHeading(heading + gaussian(2.0));
        dto.setLocation(loc);

        // 거리 센서 (cm) — 정상 범위 50~200, 간혹 20 이하 장애물
        SensorDataDto.DistancePayload dist = new SensorDataDto.DistancePayload();
        dist.setFront(simulateDistance(80));
        dist.setLeft(simulateDistance(150));
        dist.setRight(simulateDistance(150));
        dto.setDistance(dist);

        // 열화상 (℃) — 환경 온도 25~30, 생존자 있으면 36~38
        SensorDataDto.ThermalPayload thermal = new SensorDataDto.ThermalPayload();
        thermal.setMaxTemp(25.0 + random.nextDouble() * 5.0);
        dto.setThermal(thermal);

        // 가스 (ppm) — 정상 0~20
        SensorDataDto.GasPayload gas = new SensorDataDto.GasPayload();
        gas.setLevel(10.0 + random.nextDouble() * 10.0);
        dto.setGas(gas);

        // 소리 (dB) — 정상 30~55
        SensorDataDto.SoundPayload sound = new SensorDataDto.SoundPayload();
        sound.setLevel(40.0 + random.nextDouble() * 15.0);
        dto.setSound(sound);

        // AI 생존율
        SensorDataDto.AiPayload ai = new SensorDataDto.AiPayload();
        ai.setSurvivalRate(0.05 + random.nextDouble() * 0.20); // 기본 5~25%
        dto.setAi(ai);

        return dto;
    }

    /**
     * 생존자 감지 이벤트 생성 — sensors 데이터와 별도로 alert 토픽 시뮬레이션
     */
    public AlertDto createSurvivorAlert(String robotId, Long missionId, SensorDataDto baseSensor) {
        AlertDto alert = new AlertDto();
        alert.setRobotId(robotId);
        alert.setMissionId(missionId);
        alert.setTimestamp(System.currentTimeMillis());
        alert.setLat(baseSensor.getLocation().getLat());
        alert.setLng(baseSensor.getLocation().getLng());
        alert.setSurvivalRate(0.75 + random.nextDouble() * 0.24); // 75~99%

        AlertDto.TriggerPayload triggers = new AlertDto.TriggerPayload();
        triggers.setCamera(random.nextBoolean());
        triggers.setThermal(true);   // 열화상은 항상 트리거
        triggers.setSound(random.nextBoolean());
        alert.setTriggers(triggers);

        // 생존자 감지 시 센서값 보정 (높은 열, 높은 소리)
        baseSensor.getThermal().setMaxTemp(36.0 + random.nextDouble() * 2.0);
        baseSensor.getSound().setLevel(65.0 + random.nextDouble() * 20.0);
        baseSensor.getAi().setSurvivalRate(alert.getSurvivalRate());

        log.info("🚨 [MOCK] 생존자 감지 시뮬레이션 | lat: {}, lng: {}, survivalRate: {}",
                alert.getLat(), alert.getLng(), alert.getSurvivalRate());
        return alert;
    }

    // ── private helpers ──────────────────────────────

    private void updatePosition() {
        int tickInSegment = (int)(tickCount % TICKS_PER_WAYPOINT);
        if (tickInSegment == 0) {
            waypointIndex = (waypointIndex + 1) % WAYPOINTS.size();
        }

        double[] target = WAYPOINTS.get(waypointIndex);
        double[] current = WAYPOINTS.get((waypointIndex - 1 + WAYPOINTS.size()) % WAYPOINTS.size());

        double ratio = (double) tickInSegment / TICKS_PER_WAYPOINT;
        currentLat = current[0] + (target[0] - current[0]) * ratio;
        currentLng = current[1] + (target[1] - current[1]) * ratio;

        // heading 계산
        double dLat = target[0] - current[0];
        double dLng = target[1] - current[1];
        heading = Math.toDegrees(Math.atan2(dLng, dLat));
        if (heading < 0) heading += 360;
    }

    private int simulateDistance(int base) {
        // 5% 확률로 장애물 (15~25cm)
        if (random.nextDouble() < 0.05) {
            return 15 + random.nextInt(10);
        }
        return Math.max(10, (int)(base + gaussian(20)));
    }

    private double gaussian(double std) {
        return random.nextGaussian() * std;
    }
}