package com.argus.server.controller;

import org.springframework.web.bind.annotation.*;

import com.argus.server.bdmodel.ExamEntity;
import com.argus.server.bdmodel.SessionEntity;
import com.argus.server.bdmodel.StudentEntity;
import com.argus.server.dto.SessionDTO;
import com.argus.server.mapper.SessionMapper;
import com.argus.server.service.ExamService;
import com.argus.server.service.NameRules;
import com.argus.server.service.SessionService;
import com.argus.server.service.StudentService;

import java.time.ZoneId;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import org.springframework.http.HttpStatus;
import org.springframework.messaging.simp.SimpMessagingTemplate;
import org.springframework.web.server.ResponseStatusException;

@RestController
@RequestMapping("/api/session")
public class SessionController {

	private final StudentService studentService;
    private final ExamService examService;
    private final SessionService sessionService;
    private final SimpMessagingTemplate ws;
    private final CommandSocketHandler commandSocketHandler;

    // um login de cada vez: dois ao mesmo tempo criavam aluno, prova ou sessão em duplicidade
    private final Object loginLock = new Object();

    public SessionController(
            StudentService studentService,
            ExamService examService,
            SessionService sessionService,
            SimpMessagingTemplate ws,
            CommandSocketHandler commandSocketHandler
        ) {
            this.studentService = studentService;
            this.examService = examService;
            this.sessionService = sessionService;
            this.ws = ws;
            this.commandSocketHandler = commandSocketHandler;
        }

    @PostMapping("/start")
    public SessionDTO start(@RequestBody SessionDTO req) {
        if (!NameRules.isValid(req.student()) || !NameRules.isValid(req.exam())) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, NameRules.MESSAGE);
        }
        SessionEntity s;
        synchronized (loginLock) {
            StudentEntity student = studentService.findOrCreate(req.student());
            ExamEntity exam = examService.findOrCreate(req.exam());

            if (exam.isClosed()) {
                throw new ResponseStatusException(
                    HttpStatus.CONFLICT,
                    "Esta prova já foi encerrada e não aceita novas sessões."
                );
            }
            if (sessionService.isBlocked(student, exam)) {
                throw new ResponseStatusException(
                    HttpStatus.FORBIDDEN,
                    "O professor encerrou a prova deste aluno. É preciso liberar o retorno."
                );
            }

            // um aluno tem uma sessão ativa por vez
            for (SessionEntity old : sessionService.findActiveInOtherExams(student, exam)) {
                sessionService.end(old);
                commandSocketHandler.sendShutdown(old.getSessionUuid());
                ws.convertAndSend("/topic/events", Map.of(
                    "type", "SESSION",
                    "action", "ENDED",
                    "student", old.getStudent().getName(),
                    "exam", old.getExam().getCode(),
                    "session", old.getSessionUuid()
                ));
            }

            s = sessionService.findOrCreate(student, exam);
        }

        Map<String, Object> startedPayload = new HashMap<>();
        startedPayload.put("type", "SESSION");
        startedPayload.put("action", "STARTED");
        startedPayload.put("student", s.getStudent().getName());
        startedPayload.put("exam", s.getExam().getCode());
        startedPayload.put("session", s.getSessionUuid()); // ← chave que faltava
        startedPayload.put("studentStart", sessionService.timerStart(s)
                .atZone(ZoneId.systemDefault())
                .toInstant()
                .toEpochMilli());
        // examStart só entra se a prova já foi iniciada — sem NullPointerException
        if (s.getExam().getStartedAt() != null) {
            startedPayload.put("examStart", s.getExam().getStartedAt()
                    .atZone(ZoneId.systemDefault())
                    .toInstant()
                    .toEpochMilli());
        }
        ws.convertAndSend("/topic/events", startedPayload);
//        ws.convertAndSend("/topic/events", Map.of(
//        	    "type", "SESSION",
//        	    "action", "STARTED",
//        	    "student", s.getStudent().getName(),
//        	    "exam", s.getExam().getCode(),
//        	    "session", s.getSessionUuid(),
//        	    
//        	    "studentStart", s.getStartedAt().atZone(ZoneId.systemDefault()).toInstant().toEpochMilli(),
//    	        "examStart", s.getExam().getStartedAt() != null ?
//    	                s.getExam().getStartedAt()
//    	                    .atZone(ZoneId.systemDefault())
//    	                    .toInstant()
//    	                    .toEpochMilli()
//    	                : null
//        	));
        
        Map<String, Object> initialPayload = new HashMap<>();
        initialPayload.put("type", "SESSION");
        initialPayload.put("action", "INITIAL_STATE");
        initialPayload.put("student", s.getStudent().getName());
        initialPayload.put("exam", s.getExam().getCode());
        initialPayload.put("session", s.getSessionUuid());
        initialPayload.put("status", "ONLINE");
        initialPayload.put("lastAction", "-");
        initialPayload.put("lastType", "-");
        ws.convertAndSend("/topic/events", initialPayload);
//        ws.convertAndSend("/topic/events", Map.of(
//        	    "type", "SESSION",
//        	    "action", "INITIAL_STATE",
//        	    "student", s.getStudent().getName(),
//        	    "exam", s.getExam().getCode(),
//        	    "session", s.getSessionUuid(),
//        	    "status", "ONLINE",
//        	    "lastAction", "-",
//        	    "lastType", "-"
//        	));

        return SessionMapper.toDTO(s);
    }

    @PostMapping("/end/{student}")
    public void end(@PathVariable String student) {
    	System.out.println("[SESSION] encerrada para " + student);
    	sessionService.endByStudent(student);
    }

    @GetMapping("/active")
    public SessionDTO getActiveSession() {
        SessionEntity s = sessionService
            .findFirstActive()
            .orElseThrow(() -> new ResponseStatusException(
                HttpStatus.NOT_FOUND,
                "Nenhuma sessão ativa"
            ));
        return SessionMapper.toDTO(s);
    }

    @GetMapping("/active/{student}")
    public SessionDTO getActiveByStudent(@PathVariable String student) {
        SessionEntity s = sessionService
            .findActiveByStudentName(student)
            .orElseThrow(() -> new ResponseStatusException(
                HttpStatus.NOT_FOUND,
                "Aluno não possui sessão ativa"
            ));
        return SessionMapper.toDTO(s);
    }

    @PostMapping("/exam/start/{exam}")
    public void startExam(@PathVariable String exam) {
        if (examService.findByCode(exam).map(ExamEntity::isClosed).orElse(false)) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "Esta prova já foi encerrada.");
        }
        ExamEntity e = examService.startExam(exam);

        long examStartMillis = e.getStartedAt()
            .atZone(ZoneId.systemDefault())
            .toInstant().toEpochMilli();

        ws.convertAndSend("/topic/events", Map.of(
            "type", "EXAM",
            "action", "STARTED",
            "exam", exam,
            "examStart", examStartMillis
        ));
    }

    // Encerramento DEFINITIVO da prova: diferente do "Encerrar todas as provas"
    // do CommandController (que só finaliza sessões ativas), isto também marca
    // o código da prova como fechado, para que /api/session/start rejeite
    // qualquer tentativa futura de reabrir uma sessão nela (ver método start acima).
    @PostMapping("/exam/close/{exam}")
    public void closeExam(@PathVariable String exam) {
        // um código digitado errado criava uma prova nova já fechada e mostrava "sucesso"
        if (examService.findByCode(exam).isEmpty()) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "Não existe prova com este código.");
        }
        examService.closeExam(exam);

        List<SessionEntity> sessions = sessionService.findAllActive().stream()
            .filter(s -> s.getExam().getCode().equals(exam))
            .toList();

        sessions.forEach(s -> {
            sessionService.end(s);
            commandSocketHandler.sendShutdown(s.getSessionUuid());
            ws.convertAndSend("/topic/events", Map.of(
                "type", "SESSION",
                "action", "ENDED",
                "student", s.getStudent().getName(),
                "exam", s.getExam().getCode(),
                "session", s.getSessionUuid()
            ));
        });

        ws.convertAndSend("/topic/events", Map.of(
            "type", "EXAM",
            "action", "CLOSED",
            "exam", exam
        ));
    }
}
