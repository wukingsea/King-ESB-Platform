package com.king.esb.admin.service;

import com.king.esb.admin.persistence.entity.RouteRecord;
import com.king.esb.admin.persistence.mapper.RouteConfigMapper;
import com.king.esb.admin.persistence.repository.RouteRepository;
import com.king.esb.core.route.RouteDefinition;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.util.List;
import java.util.Optional;

import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * Pins the auto-publish semantics of {@link RouteService#update}: by default updates are only
 * persisted (explicit publish stays the source of truth), while deployments that set
 * {@code esb.routes.auto-publish-on-update=true} get "update takes effect immediately".
 */
@ExtendWith(MockitoExtension.class)
class RouteServiceTest {

    @Mock
    private RouteRepository repository;

    @Mock
    private RouteConfigMapper mapper;

    @Mock
    private AuditService auditService;

    @Mock
    private RoutePublishService publishService;

    @Test
    void updateDoesNotAutoPublishByDefault() {
        RouteRecord record = new RouteRecord();
        stubUpdate(record);

        service(false).update("route-1", definition(), "actor");

        verify(publishService, never()).publish(anyString(), anyString());
    }

    @Test
    void updateAutoPublishesWhenConfigured() {
        RouteRecord record = new RouteRecord();
        stubUpdate(record);

        service(true).update("route-1", definition(), "actor");

        verify(publishService).publish("route-1", "actor");
    }

    // ---------------------------------------------------------------- helpers

    private RouteService service(boolean autoPublishOnUpdate) {
        return new RouteService(repository, mapper, auditService, publishService, autoPublishOnUpdate);
    }

    private void stubUpdate(RouteRecord record) {
        when(repository.findById("route-1")).thenReturn(Optional.of(record));
        when(repository.existsByNameAndIdNot("orders", "route-1")).thenReturn(false);
        when(repository.save(record)).thenReturn(record);
    }

    private RouteDefinition definition() {
        return new RouteDefinition("route-1", "orders", null, "/api/orders", "GET", 100, true,
                null, null, List.of(), null);
    }
}
