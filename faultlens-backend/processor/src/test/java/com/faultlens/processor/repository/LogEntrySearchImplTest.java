package com.faultlens.processor.repository;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.faultlens.processor.model.LogEntry;
import jakarta.persistence.EntityManager;
import jakarta.persistence.EntityManagerFactory;
import jakarta.persistence.PersistenceUnitUtil;
import jakarta.persistence.TypedQuery;
import jakarta.persistence.criteria.CriteriaBuilder;
import jakarta.persistence.criteria.CriteriaQuery;
import jakarta.persistence.criteria.Order;
import jakarta.persistence.criteria.Path;
import jakarta.persistence.criteria.Predicate;
import jakarta.persistence.criteria.Root;
import jakarta.persistence.metamodel.EntityType;
import jakarta.persistence.metamodel.Metamodel;
import jakarta.persistence.metamodel.SingularAttribute;
import jakarta.persistence.metamodel.Type;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Slice;
import org.springframework.data.domain.Sort;
import org.springframework.data.jpa.domain.Specification;

class LogEntrySearchImplTest {

    @Test
    void searchSliceFetchesSizePlusOneWithoutCountQueryAndSetsHasNextTrue() {
        LogEntry first = entry(1L);
        LogEntry second = entry(2L);
        LogEntry overflow = entry(3L);
        StubbedEntityManager stub = stubEntityManager(List.of(first, second, overflow));

        LogEntrySearchImpl search = new LogEntrySearchImpl(stub.entityManager());
        Specification<LogEntry> spec = (root, query, cb) -> cb.like(cb.lower(root.get("message")), "%timeout%");
        PageRequest pageable = PageRequest.of(1, 2, Sort.by(Sort.Direction.DESC, "timestamp"));

        Slice<LogEntry> slice = search.searchSlice(7L, spec, pageable);

        assertThat(slice.getContent()).containsExactly(first, second);
        assertThat(slice.hasNext()).isTrue();
        assertThat(slice.getNumber()).isEqualTo(1);
        assertThat(slice.getSize()).isEqualTo(2);

        // Exactly one query (select size + 1 rows); never a count query.
        verify(stub.entityManager(), times(1)).createQuery(any(CriteriaQuery.class));
        verify(stub.criteriaBuilder(), never()).createQuery(Long.class);
        verify(stub.query()).setFirstResult(2);
        verify(stub.query()).setMaxResults(3);
        // Project predicate is always applied.
        verify(stub.root()).get("projectId");
        verify(stub.criteriaBuilder()).equal(any(), eq(7L));
    }

    @Test
    void searchSliceAtExactPageBoundarySetsHasNextFalse() {
        LogEntry first = entry(10L);
        LogEntry second = entry(11L);
        StubbedEntityManager stub = stubEntityManager(List.of(first, second));

        LogEntrySearchImpl search = new LogEntrySearchImpl(stub.entityManager());
        PageRequest pageable = PageRequest.of(0, 2, Sort.by(Sort.Direction.DESC, "timestamp"));

        Slice<LogEntry> slice = search.searchSlice(7L, Specification.unrestricted(), pageable);

        assertThat(slice.getContent()).containsExactly(first, second);
        assertThat(slice.hasNext()).isFalse();
        verify(stub.entityManager(), times(1)).createQuery(any(CriteriaQuery.class));
        verify(stub.criteriaBuilder(), never()).createQuery(Long.class);
        verify(stub.query()).setFirstResult(0);
        verify(stub.query()).setMaxResults(3);
    }

    private static LogEntry entry(long id) {
        LogEntry entry = new LogEntry();
        entry.setId(id);
        entry.setProjectId(7L);
        return entry;
    }

    @SuppressWarnings({"unchecked", "rawtypes"})
    private static StubbedEntityManager stubEntityManager(List<LogEntry> rows) {
        EntityManager em = mock(EntityManager.class);
        EntityManagerFactory emf = mock(EntityManagerFactory.class);
        PersistenceUnitUtil puu = mock(PersistenceUnitUtil.class);
        Metamodel metamodel = mock(Metamodel.class);
        EntityType<LogEntry> entityType = mock(EntityType.class);
        SingularAttribute idAttr = mock(SingularAttribute.class);
        Type idType = mock(Type.class);
        CriteriaBuilder cb = mock(CriteriaBuilder.class);
        CriteriaQuery<LogEntry> cq = mock(CriteriaQuery.class);
        Root<LogEntry> root = mock(Root.class);
        TypedQuery<LogEntry> typedQuery = mock(TypedQuery.class);
        Path path = mock(Path.class);
        Predicate predicate = mock(Predicate.class);

        when(em.getEntityManagerFactory()).thenReturn(emf);
        when(emf.getPersistenceUnitUtil()).thenReturn(puu);
        when(em.getMetamodel()).thenReturn(metamodel);
        when(metamodel.managedType(LogEntry.class)).thenReturn(entityType);
        when(entityType.getJavaType()).thenReturn(LogEntry.class);
        when(entityType.getName()).thenReturn("LogEntry");
        when(entityType.hasSingleIdAttribute()).thenReturn(true);
        when(entityType.getIdType()).thenReturn(idType);
        when(idType.getJavaType()).thenReturn(Long.class);
        when(entityType.getId(Long.class)).thenReturn(idAttr);
        when(idAttr.getJavaType()).thenReturn(Long.class);
        when(idAttr.getName()).thenReturn("id");
        when(em.getCriteriaBuilder()).thenReturn(cb);
        when(cb.createQuery(LogEntry.class)).thenReturn(cq);
        when(cq.from(LogEntry.class)).thenReturn(root);
        doReturn(LogEntry.class).when(root).getJavaType();
        when(root.getModel()).thenReturn(entityType);
        when(cq.select(root)).thenReturn(cq);
        when(cq.where(any(Predicate.class))).thenReturn(cq);
        when(cq.orderBy(any(List.class))).thenReturn(cq);
        when(root.get(any(String.class))).thenReturn(path);
        when(cb.equal(any(), any())).thenReturn(predicate);
        when(cb.lower(any())).thenReturn(path);
        when(cb.like(any(), any(String.class))).thenReturn(predicate);
        when(cb.and(any(Predicate.class), any(Predicate.class))).thenReturn(predicate);
        when(cb.desc(any())).thenReturn(mock(Order.class));
        when(em.createQuery(cq)).thenReturn(typedQuery);
        when(typedQuery.setFirstResult(any(Integer.class))).thenReturn(typedQuery);
        when(typedQuery.setMaxResults(any(Integer.class))).thenReturn(typedQuery);
        when(typedQuery.getResultList()).thenReturn(rows);

        return new StubbedEntityManager(em, cb, root, typedQuery);
    }

    private record StubbedEntityManager(
            EntityManager entityManager,
            CriteriaBuilder criteriaBuilder,
            Root<LogEntry> root,
            TypedQuery<LogEntry> query) {
    }
}
