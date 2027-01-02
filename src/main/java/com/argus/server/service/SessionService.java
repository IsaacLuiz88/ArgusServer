package com.argus.server.service;

import com.argus.server.bdmodel.*;
import com.argus.server.repository.SessionRepository;
import org.springframework.stereotype.Service;

import java.text.Normalizer;
import java.time.Duration;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

@Service
public class SessionService {

	private final SessionRepository repo;
	private final ActivityService activityService;

	public SessionService(SessionRepository repo, ActivityService activityService) {
		this.repo = repo;
		this.activityService = activityService;
	}

	// O id da sessão vai em URL (/ws-command/{id}), em JSON e em atributos HTML. Nomes reais
	// têm espaço, acento, "/" etc. ("Ângela Maria") e quebravam a conexão do plugin; aqui vira
	// ASCII simples ("Angela_Maria"). O sufixo aleatório mantém o id único.
	static String safeIdPart(String value) {
		String s = Normalizer.normalize(value == null ? "" : value, Normalizer.Form.NFD)
				.replaceAll("\\p{M}+", "")
				.replaceAll("[^A-Za-z0-9_-]+", "_");
		if (s.length() > 40) s = s.substring(0, 40);
		return s.isEmpty() ? "x" : s;
	}

	public SessionEntity create(StudentEntity student, ExamEntity exam) {
		SessionEntity s = new SessionEntity();
        s.setStudent(student);
        s.setExam(exam);
        
        // PADRONIZADO: nome_prova_uuid
        String uuid = String.format("%s_%s_%s", 
            safeIdPart(student.getName()), 
            safeIdPart(exam.getCode()), 
            UUID.randomUUID().toString().substring(0, 8)); // UUID curto para facilitar log

        s.setSessionUuid(uuid);
        s.setStartedAt(LocalDateTime.now());
        s.setStatus("ACTIVE");

        SessionEntity saved = repo.save(s);
        activityService.reset(saved);
        return saved;
	}

	public SessionEntity findOrCreate(StudentEntity student, ExamEntity exam) {
		return findActiveSession(student, exam)
                .orElseGet(() -> create(student, exam));
	}

	/**
	 * Início usado no cronômetro do aluno: o início desta sessão recuado pelo tempo que ele já
	 * fez nesta prova em sessões anteriores (bloqueio seguido de liberação abre sessão nova).
	 * O intervalo em que ficou fora não conta.
	 */
	public LocalDateTime timerStart(SessionEntity session) {
		Duration before = Duration.ZERO;
		for (SessionEntity old : repo.findByStudentAndExam_IdAndStatus(
				session.getStudent(), session.getExam().getId(), "FINISHED")) {
			if (!old.getId().equals(session.getId()) && old.getStartedAt() != null && old.getEndedAt() != null) {
				before = before.plus(Duration.between(old.getStartedAt(), old.getEndedAt()));
			}
		}
		return session.getStartedAt().minus(before);
	}

	public SessionEntity save(SessionEntity session) {
		return repo.save(session);
	}

	public void end(SessionEntity session) {
		session.setStatus("FINISHED");
		session.setEndedAt(LocalDateTime.now());
		repo.save(session);
	}

	public Optional<SessionEntity> findByUuid(String uuid) {
	    return repo.findBySessionUuid(uuid);
	}

	public Optional<SessionEntity> findFirstActive() {
		return repo.findFirstByStatus("ACTIVE");
	}

	public Optional<SessionEntity> findActiveByStudentName(String student) {
		return repo.findFirstByStudentNameAndStatusOrderByIdDesc(student, "ACTIVE");
	}

	public void endByStudent(String student) {
		findActiveByStudentName(student).ifPresent(this::end);
	}

	public List<SessionEntity> findAllActive() {
	    return repo.findAllActive();
	}

	public Optional<SessionEntity> findActiveSession(StudentEntity student, ExamEntity exam) {
	    return repo.findFirstByStudentAndExamAndStatusOrderByIdDesc(student, exam, "ACTIVE");
	}

	// Sessões ativas do aluno em OUTRAS provas (ficaram abertas, p. ex. Eclipse fechado sem encerrar).
	public List<SessionEntity> findActiveInOtherExams(StudentEntity student, ExamEntity exam) {
		return repo.findByStudentAndStatus(student, "ACTIVE").stream()
				.filter(s -> !s.getExam().getId().equals(exam.getId()))
				.toList();
	}

	// Encerramento pelo professor: além de finalizar, impede o aluno de voltar sozinho.
	public void block(SessionEntity session) {
		session.setBlocked(true);
		end(session);
	}

	public boolean isBlocked(StudentEntity student, ExamEntity exam) {
		return repo.existsByStudentAndExamAndBlockedTrue(student, exam);
	}

	public List<SessionEntity> findBlocked() {
		return repo.findByBlockedTrue();
	}

	public boolean release(String student, String exam) {
		List<SessionEntity> blocked = repo.findByBlockedTrue().stream()
				.filter(s -> s.getStudent().getName().equalsIgnoreCase(student)
						&& s.getExam().getCode().equalsIgnoreCase(exam))
				.toList();
		blocked.forEach(s -> s.setBlocked(false));
		repo.saveAll(blocked);
		return !blocked.isEmpty();
	}
}
