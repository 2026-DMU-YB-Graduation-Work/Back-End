# 파일 구조

```
hexapod-server/
├── build.gradle
├── src/main/
│   ├── java/com/hexapod/
│   │   ├── HexapodApplication.java
│   │   │
│   │   ├── config/
│   │   │   ├── MqttConfig.java           # MQTT 브로커 연결 설정
│   │   │   └── WebSocketConfig.java      # STOMP WebSocket 설정
│   │   │
│   │   ├── domain/
│   │   │   ├── entity/
│   │   │   │   ├── Robot.java            # 로봇 엔티티
│   │   │   │   ├── Mission.java          # 미션 세션 엔티티
│   │   │   │   ├── SensorLog.java        # 센서 시계열 로그
│   │   │   │   └── SurvivorMark.java     # 생존자 마킹
│   │   │   └── dto/
│   │   │       ├── SensorDataDto.java    # 라즈베리파이 → 백엔드 수신 DTO
│   │   │       ├── AlertDto.java         # 생존자 감지 이벤트 DTO
│   │   │       └── SensorBroadcastDto.java # 백엔드 → 프론트 송신 DTO
│   │   │
│   │   ├── mqtt/
│   │   │   ├── MqttSubscriber.java       # MQTT 토픽 구독 및 메시지 수신
│   │   │   └── MqttPublisher.java        # 라즈베리파이로 명령 송신
│   │   │
│   │   ├── service/
│   │   │   ├── SensorService.java        # 센서 데이터 처리 & 저장
│   │   │   └── SurvivorService.java      # 생존자 마킹 처리
│   │   │
│   │   ├── repository/
│   │   │   ├── SensorLogRepository.java
│   │   │   ├── MissionRepository.java
│   │   │   └── SurvivorMarkRepository.java
│   │   │
│   │   └── websocket/
│   │       └── WebSocketPublisher.java   # 프론트로 실시간 데이터 브로드캐스트
│   │
│   └── resources/
│       └── application.yml
```

통신 프로토콜 선택
구간프로토콜이유라즈베리파이 → 백엔드MQTTIoT 표준, 경량, 비동기백엔드 → ReactWebSocket (STOMP)실시간 양방향, 구독 모델React → 백엔드 (명령)REST API로봇 제어 명령
