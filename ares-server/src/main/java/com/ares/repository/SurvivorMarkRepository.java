package com.ares.repository;

import com.ares.domain.entity.SurvivorMark;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.EntityGraph;
import org.springframework.stereotype.Repository;

import java.util.List;
import java.util.Optional;

@Repository
public interface SurvivorMarkRepository extends JpaRepository<SurvivorMark, Long> {

    @EntityGraph(attributePaths = "mission")
    List<SurvivorMark> findByMissionIdOrderByDetectedAtDesc(Long missionId);

    @Override
    @EntityGraph(attributePaths = "mission")
    List<SurvivorMark> findAll();

    void deleteByMissionId(Long missionId);

    Optional<SurvivorMark> findTopByRobotIdOrderByDetectedAtDesc(String robotId);

    Optional<SurvivorMark> findByEventId(String eventId);
}
