package com.faultlens.api.config;

import jakarta.annotation.PostConstruct;
import jakarta.persistence.EntityManagerFactory;
import java.util.List;
import java.util.Objects;
import lombok.RequiredArgsConstructor;
import org.hibernate.engine.spi.SessionFactoryImplementor;
import org.hibernate.event.spi.EventType;
import org.hibernate.event.spi.PreUpdateEvent;
import org.hibernate.event.spi.PreUpdateEventListener;
import org.springframework.stereotype.Component;

/**
 * Refuses an entity update whose workspace or project differs from the stored row's (P11 / 7).
 *
 * <p>Rows never move between projects, so a difference means that an entity built by hand, with the
 * id of a row of another project, was passed to {@code save()}. Hibernate would merge it into that
 * row: it loads the row by id alone, and the project columns are not updatable, so nothing else
 * would notice. Covers every entity with these attributes, but no bulk or plain SQL statement.
 */
@Component
@RequiredArgsConstructor
public class ProjectMoveGuard implements PreUpdateEventListener {
    private static final List<String> TENANT_ATTRIBUTES = List.of("workspaceId", "projectId");

    private final transient EntityManagerFactory entityManagerFactory;

    @PostConstruct
    void register() {
        entityManagerFactory.unwrap(SessionFactoryImplementor.class).getEventEngine().getListenerRegistry()
                .appendListeners(EventType.PRE_UPDATE, this);
    }

    /** Called with the state as loaded and as it is about to be written; false lets the update run. */
    @Override
    public boolean onPreUpdate(PreUpdateEvent event) {
        List<String> names = List.of(event.getPersister().getPropertyNames());
        if (names.containsAll(TENANT_ATTRIBUTES)) {
            for (String attribute : TENANT_ATTRIBUTES) {
                int index = names.indexOf(attribute);
                if (event.getOldState() == null
                        || !Objects.equals(event.getOldState()[index], event.getState()[index])) {
                    throw new IllegalStateException("%s %s is stored with another %s; it cannot be moved"
                            .formatted(event.getPersister().getEntityName(), event.getId(), attribute));
                }
            }
        }
        return false;
    }
}
