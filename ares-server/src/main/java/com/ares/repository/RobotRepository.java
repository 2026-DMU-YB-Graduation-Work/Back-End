package com.ares.repository;

import com.ares.domain.entity.Robot;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import jakarta.persistence.LockModeType;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;

import java.util.Optional;
import java.util.List;
import java.time.LocalDateTime;

@Repository
public interface RobotRepository extends JpaRepository<Robot, Long> {
    Optional<Robot> findByRobotKey(String robotKey);
    boolean existsByRobotKey(String robotKey);
    boolean existsByRobotKeyAndUsageStatus(String robotKey, Robot.UsageStatus usageStatus);

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select r from Robot r where r.robotKey = :robotKey")
    Optional<Robot> findByRobotKeyForUpdate(String robotKey);

    @Modifying(clearAutomatically = true, flushAutomatically = true)
    @Query("update Robot r set r.status = :offlineStatus " +
            "where r.status = :onlineStatus and r.lastSeenAt < :cutoff")
    int markStaleRobotsOffline(
            @Param("onlineStatus") Robot.RobotStatus onlineStatus,
            @Param("offlineStatus") Robot.RobotStatus offlineStatus,
            @Param("cutoff") LocalDateTime cutoff);

    @Modifying(clearAutomatically = true, flushAutomatically = true)
    @Query("update Robot r set r.status = :status, r.lastSeenAt = :lastSeenAt " +
            "where r.robotKey = :robotKey")
    int updateConnectionState(
            @Param("robotKey") String robotKey,
            @Param("status") Robot.RobotStatus status,
            @Param("lastSeenAt") LocalDateTime lastSeenAt);

    @Modifying(clearAutomatically = true, flushAutomatically = true)
    @Query("update Robot r set r.lastSeenAt = :lastSeenAt where r.robotKey = :robotKey")
    int updateLastSeenAt(
            @Param("robotKey") String robotKey,
            @Param("lastSeenAt") LocalDateTime lastSeenAt);

    @Modifying(clearAutomatically = true, flushAutomatically = true)
    @Query("update Robot r set r.lastSeenAt = :lastSeenAt, " +
            "r.status = case when r.status = :offlineStatus then :onlineStatus else r.status end " +
            "where r.robotKey = :robotKey")
    int touchAndRecoverOffline(
            @Param("robotKey") String robotKey,
            @Param("offlineStatus") Robot.RobotStatus offlineStatus,
            @Param("onlineStatus") Robot.RobotStatus onlineStatus,
            @Param("lastSeenAt") LocalDateTime lastSeenAt);

    @Query("select r.robotKey from Robot r " +
            "where r.status = :onlineStatus and r.lastSeenAt < :cutoff")
    List<String> findRobotKeysByStatusAndLastSeenAtBefore(
            @Param("onlineStatus") Robot.RobotStatus onlineStatus,
            @Param("cutoff") LocalDateTime cutoff);

    @Modifying(clearAutomatically = true, flushAutomatically = true)
    @Query("update Robot r set r.status = :offlineStatus, r.hardwareReady = false, " +
            "r.statusReason = 'SENSOR_HEARTBEAT_TIMEOUT' " +
            "where r.robotKey = :robotKey and r.status = :onlineStatus and r.lastSeenAt < :cutoff")
    int markRobotOfflineIfStale(
            @Param("robotKey") String robotKey,
            @Param("onlineStatus") Robot.RobotStatus onlineStatus,
            @Param("offlineStatus") Robot.RobotStatus offlineStatus,
            @Param("cutoff") LocalDateTime cutoff);
}
