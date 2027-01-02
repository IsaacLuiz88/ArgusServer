package com.argus.server.repository;

import com.argus.server.bdmodel.*;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;

import java.util.List;
import java.util.Optional;

public interface SessionRepository extends JpaRepository<SessionEntity, Long> {

	Optional<SessionEntity> findBySessionUuid(String uuid);

    // "First": se o banco já tiver sessões repetidas, vale a mais nova em vez de dar erro
    Optional<SessionEntity> findFirstByStudentAndExamAndStatusOrderByIdDesc(StudentEntity student, ExamEntity exam, String status);

    Optional<SessionEntity> findFirstByStudentNameAndStatusOrderByIdDesc(String name, String status);

    List<SessionEntity> findByStudentAndStatus(StudentEntity student, String status);

    boolean existsByStudentAndExamAndBlockedTrue(StudentEntity student, ExamEntity exam);

    List<SessionEntity> findByBlockedTrue();

    List<SessionEntity> findByStudentAndExam_IdAndStatus(StudentEntity student, Long examId, String status);

    Optional<SessionEntity> findFirstByStatus(String status);
    
    Optional<SessionEntity> findByStudentAndExam(StudentEntity student, ExamEntity exam);
    
    @Query("""
    	    SELECT s FROM SessionEntity s
    	    WHERE s.status = 'ACTIVE'
    	""")
    	List<SessionEntity> findAllActive();
}
