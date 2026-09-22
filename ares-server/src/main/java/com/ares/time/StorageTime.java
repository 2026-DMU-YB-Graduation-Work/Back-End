package com.ares.time;

import java.time.LocalDateTime;
import java.time.ZoneId;

/** Matches the existing Asia/Seoul DATETIME and offsetless REST timestamp contract. */
public final class StorageTime {
    private static final ZoneId ZONE = ZoneId.of("Asia/Seoul");

    private StorageTime() {}

    public static LocalDateTime now() {
        return LocalDateTime.now(ZONE);
    }
}
