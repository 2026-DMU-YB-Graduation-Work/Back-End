package com.ares.service;

import com.ares.domain.entity.SurvivorMark;
import com.ares.repository.SurvivorMarkRepository;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/**
 * Owns the insert transaction so a unique-key loser is fully rolled back before
 * SurvivorService checks the committed winner outside this boundary.
 */
@Service
@RequiredArgsConstructor
public class SurvivorMarkWriter {

    private final SurvivorMarkRepository survivorMarkRepository;

    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public SurvivorMark insert(SurvivorMark mark) {
        return survivorMarkRepository.saveAndFlush(mark);
    }
}
