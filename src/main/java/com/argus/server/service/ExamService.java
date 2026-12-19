package com.argus.server.service;

import com.argus.server.bdmodel.ExamEntity;
import com.argus.server.repository.ExamRepository;

import java.time.LocalDateTime;
import java.util.Collection;
import java.util.List;
import java.util.Optional;

import org.springframework.stereotype.Service;

@Service
public class ExamService {

    private final ExamRepository repo;

    public ExamService(ExamRepository repo) {
        this.repo = repo;
    }
    
    public Optional<ExamEntity> findByCode(String code) {
        return repo.findByCode(code);
    }

    public ExamEntity findOrCreate(String code) {
        return repo.findByCode(code)
                .orElseGet(() -> {
                    ExamEntity e = new ExamEntity();
                    e.setCode(code);
                    return repo.save(e);
                });
    }

    public ExamEntity startExam(String code) {
        ExamEntity exam = findOrCreate(code);
        exam.setStartedAt(LocalDateTime.now());
        return repo.save(exam);
    }

    // "Encerrar todas as provas": fecha as que têm aluno ativo e as iniciadas há pouco e ainda
    // abertas. O limite evita carimbar com a data de hoje provas antigas que ficaram sem horário.
    public List<String> closeRunning(Collection<String> codesWithActiveSessions) {
        LocalDateTime recent = LocalDateTime.now().minusHours(12);
        List<ExamEntity> running = repo.findAll().stream()
                .filter(e -> !e.isClosed())
                .filter(e -> codesWithActiveSessions.contains(e.getCode())
                        || (e.getStartedAt() != null && e.getStartedAt().isAfter(recent)))
                .toList();
        running.forEach(e -> e.setEndedAt(LocalDateTime.now()));
        repo.saveAll(running);
        return running.stream().map(ExamEntity::getCode).toList();
    }

    // Encerra a prova definitivamente: nenhuma nova sessão pode ser criada
    // para este código depois disso (ver SessionController.start).
    public ExamEntity closeExam(String code) {
        ExamEntity exam = findOrCreate(code);
        exam.setEndedAt(LocalDateTime.now());
        return repo.save(exam);
    }
}
