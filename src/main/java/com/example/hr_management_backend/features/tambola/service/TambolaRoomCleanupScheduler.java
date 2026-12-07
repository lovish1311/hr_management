package com.example.hr_management_backend.features.tambola.service;

import com.example.hr_management_backend.features.tambola.model.TambolaGame;
import com.example.hr_management_backend.features.tambola.repository.TambolaGameRepository;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.time.LocalDateTime;
import java.util.List;

@Slf4j
@Component
@RequiredArgsConstructor
public class TambolaRoomCleanupScheduler {

    private static final List<String> ACTIVE_STATUSES = List.of("WAITING", "RUNNING", "PAUSED");

    private final TambolaGameRepository gameRepository;
    private final TambolaGameService gameService;

    @Value("${tambola.room.waiting-idle-ttl-minutes:120}")
    private long waitingIdleTtlMinutes;

    @Value("${tambola.room.active-idle-ttl-minutes:180}")
    private long activeIdleTtlMinutes;

    @EventListener(ApplicationReadyEvent.class)
    public void cleanupOnStartup() {
        cleanupStaleRooms();
    }

    @Scheduled(fixedDelayString = "${tambola.room.cleanup-interval-ms:300000}")
    public void cleanupStaleRooms() {
        long minTtlMinutes = Math.min(waitingIdleTtlMinutes, activeIdleTtlMinutes);
        LocalDateTime cutoff = LocalDateTime.now().minusMinutes(minTtlMinutes);

        List<TambolaGame> candidates = gameRepository.findStaleGames(ACTIVE_STATUSES, cutoff);
        if (candidates.isEmpty()) {
            return;
        }

        int expiredCount = 0;
        for (TambolaGame candidate : candidates) {
            try {
                if (gameService.expireStaleGameIfEligible(candidate.getId())) {
                    expiredCount++;
                }
            } catch (Exception e) {
                log.warn("Failed to expire stale Tambola room {} (id={}): {}",
                        candidate.getRoomCode(), candidate.getId(), e.getMessage());
            }
        }

        if (expiredCount > 0) {
            log.info("Tambola stale-room cleanup completed: expired {}/{} candidate rooms", expiredCount, candidates.size());
        }
    }
}
