# ARES Spring 백엔드

## 요구 환경

- Java 21
- MySQL 8
- Mosquitto MQTT 브로커
- 운영 프론트엔드와 Raspberry Pi의 네트워크 주소

## 설정

`ares-server/.env.example`을 복사한 뒤 실제 비밀값과 호스트를 입력한다. Spring은
`.env`를 자동으로 읽지 않으므로 systemd, Docker 또는 셸에서 환경변수로 주입해야 한다.
`ssl://localhost:8883`은 Mosquitto와 Spring이 같은 PC에서 실행되는 설정이다.
Pi는 브로커의 LAN 주소로 해석되는 인증서 호스트명을 사용한다.
모듈별 파일·TLS 이름·실제 브로커 확인 결과는 [MQTT 설정 안내](../docs/mqtt-configuration.md)를 참조한다.

필수 항목은 DB 계정, 32자 이상의 JWT 비밀키, MQTT 접속 정보,
`ARES_VIDEO_ACCESS_KEY`, `ARES_VIDEO_ALLOWED_HOSTS`이다. 영상 접근 키는 Spring이 직접
연결하는 Raspberry Pi 영상 서버와 같아야 하며 허용 호스트에는 URL이 아닌 호스트/IP만 적는다.

`ssl://` 주소만으로 broker 신뢰가 완성되지는 않는다. 사설 CA 운영 환경은 Spring 서비스
JVM truststore에 CA를 넣고 broker hostname을 인증서 SAN과 일치시킨다.

```bash
keytool -importcert -alias ares-mqtt-ca -file /etc/ares/mqtt-ca.crt \
  -keystore /etc/ares/mqtt-truststore.p12 -storetype PKCS12
```

`keytool`이 요청하는 새 비밀번호를 secret manager/systemd credential에 저장하고 다음
환경변수를 서비스에 주입한다. 값 자체는 저장소나 명령 이력에 기록하지 않는다.

```text
ARES_MQTT_TRUST_STORE=/etc/ares/mqtt-truststore.p12
ARES_MQTT_TRUST_STORE_PASSWORD=<service secret>
ARES_MQTT_TRUST_STORE_TYPE=PKCS12
```

운영 기본값은 `ARES_MQTT_REQUIRE_AUTH=true`, `ARES_MQTT_CLEAN_SESSION=false`이다.
persistent QoS session을 복구하려면 `ARES_MQTT_CLIENT_ID`를 backend 인스턴스마다
고유하고 재시작 사이에는 안정적으로 유지한다. `command-result` 구독 패턴은
`ARES_MQTT_COMMAND_RESULT_TOPIC`으로 변경할 수 있다.
Mosquitto ACL은 backend에 sensor/alert/status/command-result read와 command write만
허용한다. 운영에서 TLS 비활성, 익명 broker, 공유 robot 계정을 사용하지 않는다.

초기 관리자 비밀번호(`ARES_ADMIN_PASSWORD`)는 12자 이상·UTF-8 72바이트 이하로 설정한다.
일반 회원가입은 8자 이상·72바이트 이하이며, 로그인에서도 72바이트 초과 입력을 거부한다.
기존 BCrypt 해시는 원문 길이를 알 수 없어 자동 보정하지 않으므로, 과거에 상한을 초과한
비밀번호를 사용한 계정은 별도로 재설정해야 한다.

## 검증 및 실행

```bash
cd ares-server
./gradlew clean test
./gradlew bootRun
```

wrapper는 Spring Boot 3.2.x와 호환되는 Gradle 8.7 및 공식 SHA-256으로 고정한다.

운영 환경에서는 `ARES_DDL_AUTO=validate`를 유지하고 `Database/README.md` 순서로 MySQL
스키마를 먼저 적용한다. 테스트 프로필은 H2와 mock 센서를 사용한다.

## 데이터 흐름

```text
Raspberry Pi
  ├─ hexapod/{robotId}/sensors ─┐
  ├─ hexapod/{robotId}/alert   ─┼─> Spring ─> MySQL + STOMP WebSocket
  └─ hexapod/{robotId}/status  ─┘

React ─> REST 제어 API ─> hexapod/{robotId}/command ─> Raspberry Pi ─> Arduino
React ─> 인증된 영상 API ─> Spring 프록시 ─> Raspberry Pi /video_feed
```

## 주요 경로

- 인증: `/api/auth/login`, `/api/auth/register`
- 로봇: `/api/robots`, `PATCH /api/robots/{robotId}/video` (관리자 전용 영상 주소 변경)
- 최신 로봇 상태: `GET /api/robots/{robotId}/status` (관리자 또는 현재 배정 운영자)
- 제어: `/api/robots/{robotId}/command/move`, `/stop`
- 미션·구역: `/api/missions/**`
- 센서·탐지: `/api/sensors/**`, `/api/survivors/**`
- 영상: `/api/video/{robotId}`
- WebSocket: `/ws`, `/topic/sensors/{robotId}`, `/topic/alert/{robotId}`
- 로봇 상태/명령 결과: `/topic/status/{robotId}`

명령 envelope은 `commandId`, `gait`, `issuedAt`을 포함한다. Pi의 command-result
`RECEIVED/APPLIED/FAILED`는 같은 robot의 status STOMP topic으로 전달된다. 센서
`measuredAt`은 장치 측정 시각, `receivedAt`은 Spring 수신 시각이며 안전 판단에는
오래된 `measuredAt`을 사용한다.

`sensor_logs`는 `(robot_id,timestamp)`, `survivor_marks`는 `event_id` unique key로 QoS 1
재전송을 멱등 처리한다. cache와 STOMP는 DB commit 이후에만 갱신한다. 미션이 없는 유효한
사람 탐지도 `mission_id=NULL`로 보존하며, Pi eventId/bbox/frame/위치 출처가 이력 API에
남는다.

구역 배정 해제 계열 API는 안전 STOP의 `APPLIED`를 기다린다. `FAILED`, broker 오류 또는
timeout이면 배정을 유지하고 로봇을 안전 잠금 상태로 둔다. 안전 STOP 재시도가 `APPLIED`될
때까지 `STOP` 외 이동 명령은 거부되며, 성공한 경우에도 배정 트랜잭션 완료 후 잠금이 풀린다.
timeout이면 트랜잭션을 롤백해 로봇을 `AVAILABLE`로 만들지 않는다.

REST, 영상, STOMP 구독은 JWT와 역할/배정 권한을 검사한다. 제어 명령은 발행 시각,
브라우저 제어 세션, 로봇 온라인 상태와 운영자 배정을 모두 통과해야 MQTT로 전달된다.

기존 DB에 이번 배정 시작시각 기능을 적용할 때는 백엔드 배포 전에
`Database/migrate_assignment_time_20260927.sql`을 한 번 적용한다. 상세 순서 및 기존 NULL
배정의 재배정 절차는 [DB 안내](../Database/README.md#배정-시작-시각-2026-09-27)를 따른다.
