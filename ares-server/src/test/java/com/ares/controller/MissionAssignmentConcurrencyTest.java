package com.ares.controller;

import com.ares.domain.entity.Mission;
import com.ares.domain.entity.Robot;
import com.ares.domain.entity.User;
import com.ares.domain.entity.Zone;
import com.ares.repository.*;
import com.ares.service.ResourceAccessService;
import com.ares.service.RobotCommandService;
import com.ares.time.StorageTime;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.orm.jpa.DataJpaTest;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.*;
import java.util.function.IntSupplier;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

@DataJpaTest
@Transactional(propagation = Propagation.NOT_SUPPORTED)
class MissionAssignmentConcurrencyTest {
    @Autowired MissionRepository missions;
    @Autowired ZoneRepository zones;
    @Autowired RobotRepository robots;
    @Autowired UserRepository users;
    @Autowired PlatformTransactionManager transactions;
    private TransactionTemplate tx;
    private MissionController controller;
    private RobotCommandService commands;
    private String operator;
    private UsernamePasswordAuthenticationToken auth;
    private User user;

    @BeforeEach
    void setup() {
        tx = new TransactionTemplate(transactions);
        // H2 REPEATABLE_READ keeps old predicate snapshots even for FOR UPDATE, unlike
        // MySQL current locking reads. Use READ_COMMITTED to verify row-lock serialization.
        tx.setIsolationLevel(TransactionDefinition.ISOLATION_READ_COMMITTED);
        commands = mock(RobotCommandService.class);
        when(commands.emergencyStopAndAwaitApplied(anyString(), anyLong()))
                .thenReturn(RobotCommandService.StopResult.APPLIED);
        controller = new MissionController(missions, robots, users, zones,
                mock(SensorLogRepository.class), mock(SurvivorMarkRepository.class),
                mock(ResourceAccessService.class), commands);
        operator = "op-" + UUID.randomUUID();
        auth = new UsernamePasswordAuthenticationToken(operator, null,
                List.of(new SimpleGrantedAuthority("ROLE_OPERATOR")));
        user = tx.execute(status -> users.saveAndFlush(User.builder()
                .username(operator).password("test-hash").name("Test operator")
                .role(User.Role.OPERATOR).status(User.UserStatus.APPROVED).build()));
    }

    @Test
    void concurrentAssignmentsAcrossMissionsPermitOnlyOneZonePerOperator() throws Exception {
        Zone first = createZone();
        Zone second = createZone();
        String firstRobot = createRobot();
        String secondRobot = createRobot();

        assertEquals(List.of(200, 400), overlap(
                () -> assign(first.getId(), firstRobot),
                () -> assign(second.getId(), secondRobot)));

        tx.executeWithoutResult(status -> {
            assertEquals(Zone.ZoneStatus.RUNNING, zones.findById(first.getId()).orElseThrow().getStatus());
            assertEquals(Zone.ZoneStatus.READY, zones.findById(second.getId()).orElseThrow().getStatus());
            assertEquals(Robot.UsageStatus.AVAILABLE,
                    robots.findByRobotKey(secondRobot).orElseThrow().getUsageStatus());
        });
    }

    @Test
    void endingMissionBeforeConcurrentAssignmentPreventsAssignment() throws Exception {
        Zone zone = createZone();
        String robot = createRobot();

        assertEquals(List.of(200, 400), overlap(
                () -> controller.endMission(zone.getMission().getId()).getStatusCode().value(),
                () -> assign(zone.getId(), robot)));
        tx.executeWithoutResult(status -> {
            Zone stored = zones.findById(zone.getId()).orElseThrow();
            assertEquals(Zone.ZoneStatus.COMPLETED, stored.getStatus());
            assertNull(stored.getRobotId());
            assertNull(stored.getAssignedAt());
        });
        verifyNoInteractions(commands);
    }

    @Test
    void assigningBeforeConcurrentMissionEndStopsTheNewlyAssignedRobot() throws Exception {
        Zone zone = createZone();
        String robot = createRobot();

        assertEquals(List.of(200, 200), overlap(
                () -> assign(zone.getId(), robot),
                () -> controller.endMission(zone.getMission().getId()).getStatusCode().value()));
        verify(commands).emergencyStopAndAwaitApplied(eq(robot), anyLong());
        tx.executeWithoutResult(status -> {
            Zone stored = zones.findById(zone.getId()).orElseThrow();
            assertEquals(Zone.ZoneStatus.COMPLETED, stored.getStatus());
            assertNull(stored.getRobotId());
            assertNull(stored.getAssignedAt());
            assertEquals(robot, stored.getLastRobotId());
            assertEquals(Robot.UsageStatus.AVAILABLE,
                    robots.findByRobotKey(robot).orElseThrow().getUsageStatus());
        });
    }

    @Test
    void retryKeepsEpochAndLegacyNullWhileReleaseAndNewAssignmentCreateNewEpoch() {
        Zone zone = createZone();
        String robot = createRobot();
        LocalDateTime before = StorageTime.now();
        assertEquals(Integer.valueOf(200), tx.execute(status -> assign(zone.getId(), robot)));
        LocalDateTime first = tx.execute(status -> zones.findById(zone.getId()).orElseThrow().getAssignedAt());
        assertNotNull(first);
        assertFalse(first.isBefore(before));
        assertEquals(Integer.valueOf(200), tx.execute(status -> assign(zone.getId(), robot)));
        assertEquals(first, tx.execute(status -> zones.findById(zone.getId()).orElseThrow().getAssignedAt()));

        tx.executeWithoutResult(status -> zones.findById(zone.getId()).orElseThrow().setAssignedAt(null));
        assertEquals(Integer.valueOf(200), tx.execute(status -> assign(zone.getId(), robot)));
        assertNull(tx.execute(status -> zones.findById(zone.getId()).orElseThrow().getAssignedAt()));
        assertEquals(Integer.valueOf(200), tx.execute(status -> controller.releaseZoneAssignment(zone.getId(), auth)
                .getStatusCode().value()));
        assertNull(tx.execute(status -> zones.findById(zone.getId()).orElseThrow().getAssignedAt()));
        assertEquals(Integer.valueOf(200), tx.execute(status -> assign(zone.getId(), robot)));
        LocalDateTime reassigned = tx.execute(status -> zones.findById(zone.getId()).orElseThrow().getAssignedAt());
        assertNotNull(reassigned);
        assertTrue(reassigned.isAfter(first));
    }

    private int assign(Long zoneId, String robot) {
        return controller.assignOperatorAndRobot(zoneId, Map.of("robotId", robot), auth)
                .getStatusCode().value();
    }

    private Zone createZone() {
        return tx.execute(status -> {
            Mission mission = missions.saveAndFlush(Mission.builder().user(user)
                    .sido("city").sigungu("district").dong("town").description("test")
                    .startedAt(StorageTime.now()).status(Mission.MissionStatus.IN_PROGRESS).build());
            return zones.saveAndFlush(Zone.builder().mission(mission).zoneName("test").build());
        });
    }

    private String createRobot() {
        String key = "robot-" + UUID.randomUUID();
        tx.executeWithoutResult(status -> robots.saveAndFlush(Robot.builder().robotKey(key)
                .videoUrl("http://localhost/video_feed").createdAt(StorageTime.now())
                .status(Robot.RobotStatus.ONLINE).hardwareReady(true).lastSeenAt(StorageTime.now())
                .usageStatus(Robot.UsageStatus.AVAILABLE).build()));
        return key;
    }

    /** Hold the first transaction before commit so the contender must observe committed state after waiting. */
    private List<Integer> overlap(IntSupplier first, IntSupplier second) throws Exception {
        CountDownLatch firstApplied = new CountDownLatch(1);
        CountDownLatch commitFirst = new CountDownLatch(1);
        CountDownLatch secondStarted = new CountDownLatch(1);
        ExecutorService executor = Executors.newFixedThreadPool(2);
        try {
            Future<Integer> a = executor.submit(() -> tx.execute(status -> {
                int result = first.getAsInt();
                firstApplied.countDown();
                await(commitFirst);
                return result;
            }));
            assertTrue(firstApplied.await(5, TimeUnit.SECONDS));
            Future<Integer> b = executor.submit(() -> tx.execute(status -> {
                secondStarted.countDown();
                return second.getAsInt();
            }));
            assertTrue(secondStarted.await(5, TimeUnit.SECONDS));
            assertThrows(TimeoutException.class, () -> b.get(200, TimeUnit.MILLISECONDS));
            commitFirst.countDown();
            return List.of(a.get(5, TimeUnit.SECONDS), b.get(5, TimeUnit.SECONDS));
        } finally {
            commitFirst.countDown();
            executor.shutdownNow();
        }
    }

    private static void await(CountDownLatch latch) {
        try {
            if (!latch.await(5, TimeUnit.SECONDS)) throw new IllegalStateException("latch timed out");
        } catch (InterruptedException exception) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException(exception);
        }
    }
}
