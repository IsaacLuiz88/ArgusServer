package com.argus.server.controller;

import java.util.List;
import org.springframework.http.HttpStatus;
import org.springframework.web.server.ResponseStatusException;
import org.springframework.web.bind.annotation.GetMapping;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.messaging.simp.SimpMessagingTemplate;
import org.springframework.web.bind.annotation.*;
import org.springframework.scheduling.annotation.Scheduled;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.time.LocalDateTime;
import java.util.Map;

import com.argus.server.bdmodel.EventEntity;
import com.argus.server.bdmodel.SessionEntity;
import com.argus.server.model.Event;
import com.argus.server.repository.EventRepository;
import com.argus.server.service.ExamService;
import com.argus.server.service.LiveStateService;
import com.argus.server.service.SessionService;

@RestController
@RequestMapping("/api/command")
public class CommandController {

    /** Sem imagem por este tempo, com o plugin ativo, a câmera é dada como parada. */
    private static final long CAMERA_SILENCE_MS = 12_000;
    /** O heartbeat do plugin vem a cada 10 s: com mais que isto sem nada, ele é dado como fora. */
    private static final long PLUGIN_SILENCE_MS = 25_000;
    /** Tempo para a câmera abrir depois do login, antes de reclamar. */
    private static final long CAMERA_START_SECONDS = 60;

	private final SimpMessagingTemplate ws;
    private final SessionService sessionService;
    private final CommandSocketHandler commandSocketHandler;
    private final ExamService examService;
    private final LiveStateService liveState;
    private final EventRepository events;
    private final ObjectMapper mapper = new ObjectMapper();

    @Autowired
    public CommandController(
            SimpMessagingTemplate ws,
            SessionService sessionService,
            CommandSocketHandler commandSocketHandler,
            ExamService examService,
            LiveStateService liveState,
            EventRepository events
    ) {
        this.liveState = liveState;
        this.events = events;
        this.ws = ws;
        this.sessionService = sessionService;
        this.commandSocketHandler = commandSocketHandler;
        this.examService = examService;
    }

    // O processo da câmera fechado não avisa nada: quem percebe é o silêncio.
    @Scheduled(initialDelay = 10_000, fixedDelay = 2_000)
    public void watchCameras() {
        long now = System.currentTimeMillis();
        // ninguém em prova: não consulta o banco (no plano gratuito ele precisa poder dormir)
        if (!liveState.anyPluginSince(now - PLUGIN_SILENCE_MS)) return;
        for (SessionEntity session : sessionService.findAllActive()) {
            LiveStateService.State state = liveState.get(session.getSessionUuid());
            // sem o plugin não há o que dizer da câmera (o painel já mostra o plugin sem sinal)
            if (state == null || now - state.lastPlugin > PLUGIN_SILENCE_MS) continue;

            boolean silent = state.lastVision == 0
                    ? session.getStartedAt().isBefore(LocalDateTime.now().minusSeconds(CAMERA_START_SECONDS))
                    : now - state.lastVision > CAMERA_SILENCE_MS;
            if (silent != state.cameraLost) {
                state.cameraLost = silent;
                record(session, silent ? "CAMERA_SEM_SINAL" : "CAMERA_VOLTOU");
            }
        }
    }

    @PostMapping("/camera/{session}")
    public String restartCamera(@PathVariable("session") String uuid) {
        SessionEntity session = sessionService.findByUuid(uuid)
                .filter(s -> "ACTIVE".equals(s.getStatus()))
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Sessão não está ativa."));
        if (!commandSocketHandler.sendRestartCamera(uuid)) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "O plugin do aluno não está conectado.");
        }
        record(session, "CAMERA_REABERTURA");
        return "OK";
    }

    /** Guarda no histórico da sessão e mostra no painel. */
    private void record(SessionEntity session, String action) {
        Event event = new Event();
        event.setType("camera");
        event.setAction(action);
        event.setStudent(session.getStudent().getName());
        event.setExam(session.getExam().getCode());
        event.setSession(session.getSessionUuid());
        event.setTimestamp(System.currentTimeMillis());

        EventEntity entity = new EventEntity();
        entity.setSession(session);
        entity.setType(event.getType());
        entity.setAction(action);
        entity.setReceivedAt(LocalDateTime.now());
        try {
            entity.setRaw(mapper.writeValueAsString(event));
        } catch (Exception e) {
            entity.setRaw("{}");
        }
        events.save(entity);
        ws.convertAndSend("/topic/events", event);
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
