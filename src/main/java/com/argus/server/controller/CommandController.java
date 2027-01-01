package com.argus.server.controller;

import java.util.List;
import org.springframework.http.HttpStatus;
import org.springframework.web.server.ResponseStatusException;
import org.springframework.web.bind.annotation.GetMapping;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.messaging.simp.SimpMessagingTemplate;
import org.springframework.web.bind.annotation.*;
import java.util.Map;

import com.argus.server.service.ExamService;
import com.argus.server.service.SessionService;

@RestController
@RequestMapping("/api/command")
public class CommandController {

	private final SimpMessagingTemplate ws;
    private final SessionService sessionService;
    private final CommandSocketHandler commandSocketHandler;
    private final ExamService examService;

    @Autowired
    public CommandController(
            SimpMessagingTemplate ws,
            SessionService sessionService,
            CommandSocketHandler commandSocketHandler,
            ExamService examService
    ) {
        this.ws = ws;
        this.sessionService = sessionService;
        this.commandSocketHandler = commandSocketHandler;
        this.examService = examService;
    }

    @PostMapping("/shutdown/{student}")
    public String sendShutdown(@PathVariable String student) {
        var session = sessionService.findActiveByStudentName(student)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Aluno sem sessão ativa."));

        // encerra no banco (bloqueando o retorno) e só então avisa plugin e dashboard
        sessionService.block(session);
        commandSocketHandler.sendShutdown(session.getSessionUuid());

        ws.convertAndSend("/topic/events",
            Map.of(
                "type", "SESSION",
                "action", "ENDED",
                "student", session.getStudent().getName(),
                "session", session.getSessionUuid(),
                "exam", session.getExam().getCode(),
                "blocked", true
            )
        );
        return "OK";
    }

    // Alunos encerrados pelo professor, em provas ainda abertas.
    @GetMapping("/blocked")
    public List<Map<String, String>> blocked() {
        return sessionService.findBlocked().stream()
                .filter(s -> !s.getExam().isClosed())
                .map(s -> Map.of(
                        "student", s.getStudent().getName(),
                        "exam", s.getExam().getCode(),
                        "session", s.getSessionUuid()))
                .toList();
    }

    @PostMapping("/release/{student}/{exam}")
    public String release(@PathVariable String student, @PathVariable String exam) {
        if (!sessionService.release(student, exam)) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "Não há bloqueio para este aluno nesta prova.");
        }
        // o painel e a página do aluno podem estar abertos ao mesmo tempo: os dois são avisados
        ws.convertAndSend("/topic/events",
            Map.of("type", "SESSION", "action", "RELEASED", "student", student, "exam", exam));
        return "OK";
    }

    @PostMapping("/shutdown-all")
    public String shutdownAll() {

        var sessions = sessionService.findAllActive();

        // 1️⃣ envia comando WS
        commandSocketHandler.sendShutdownAll();

        // 2️⃣ encerra no banco
        sessions.forEach(s -> sessionService.end(s));

        // as provas também terminam: grava o ended_at delas
        examService.closeRunning(sessions.stream().map(s -> s.getExam().getCode()).toList())
                .forEach(code -> ws.convertAndSend("/topic/events",
                        Map.of("type", "EXAM", "action", "CLOSED", "exam", code)));

        // 3️⃣ notifica dashboard
        sessions.forEach(s -> {
            ws.convertAndSend(
                "/topic/events",
                Map.of(
                    "type", "SESSION",
                    "action", "ENDED",
                    "student", s.getStudent().getName(),
                    "exam", s.getExam().getCode(),
                    "session", s.getSessionUuid()
                )
            );
        });
        return "OK";
    }
}
