package com.king.esb.admin.web.dto;

import com.king.esb.admin.persistence.entity.RouteRecord;

import java.time.Instant;

/**
 * Route representation returned by the admin API. {@code published} tells whether the persisted
 * definition is live in this node's runtime registry, so API users can see "changed but not
 * published" states instead of wondering why an update has no effect.
 */
public record RouteResponse(
        String id,
        String name,
        String description,
        String path,
        String method,
        int priority,
        boolean enabled,
        String apiKey,
        int version,
        boolean published,
        Instant createdAt,
        Instant updatedAt) {

    public static RouteResponse of(RouteRecord record, boolean published) {
        return new RouteResponse(record.getId(), record.getName(), record.getDescription(),
                record.getPath(), record.getMethod(), record.getPriority(), record.isEnabled(),
                record.getApiKey(), record.getVersion(), published,
                record.getCreatedAt(), record.getUpdatedAt());
    }
}
