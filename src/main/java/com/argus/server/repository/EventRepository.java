package com.argus.server.repository;

import com.argus.server.bdmodel.EventEntity;
import com.argus.server.bdmodel.SessionEntity;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDateTime;
import java.util.Collection;
import java.util.List;
import java.util.Optional;

public interface EventRepository extends JpaRepository<EventEntity, Long> {
    List<EventEntity> findBySessionOrderByReceivedAtDesc(SessionEntity session);

    List<EventEntity> findTop20BySessionAndTypeNotInOrderByReceivedAtDesc(SessionEntity session, Collection<String> types);

    List<EventEntity> findBySessionAndTypeOrderByReceivedAtAsc(SessionEntity session, String type);

    Optional<EventEntity> findFirstBySessionAndTypeOrderByReceivedAtDesc(SessionEntity session, String type);

    @Modifying
    @Transactional
    @Query("delete from EventEntity e where e.type = :type and e.receivedAt < :limit")
    int deleteByTypeOlderThan(@Param("type") String type, @Param("limit") LocalDateTime limit);
}
