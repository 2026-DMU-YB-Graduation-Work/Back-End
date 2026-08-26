package com.ares.repository;

import com.ares.domain.entity.Zone;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.EntityGraph;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import jakarta.persistence.LockModeType;

import java.util.List;
import java.util.Optional;

public interface ZoneRepository extends JpaRepository<Zone, Long> {
    List<Zone> findByMissionId(Long missionId);
    List<Zone> findByMissionIdAndStatus(Long missionId, Zone.ZoneStatus status);
    @EntityGraph(attributePaths = "mission")
    Optional<Zone> findTopByOperatorAndStatusOrderByIdDesc(String operator, Zone.ZoneStatus status);
    Optional<Zone> findTopByRobotIdAndStatusOrderByIdDesc(String robotId, Zone.ZoneStatus status);
    boolean existsByRobotId(String robotId);
    boolean existsByRobotIdAndOperatorAndStatus(
            String robotId, String operator, Zone.ZoneStatus status);
    boolean existsByMissionIdAndOperatorAndStatus(
            Long missionId, String operator, Zone.ZoneStatus status);

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select z from Zone z where z.id = :id")
    Optional<Zone> findByIdForUpdate(Long id);
}
