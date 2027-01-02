package com.argus.server.controller;

import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import com.argus.server.bdmodel.EventEntity;
import com.argus.server.bdmodel.SessionEntity;
import com.argus.server.model.Event;
import com.argus.server.repository.EventRepository;
import com.argus.server.service.LiveStateService;
import com.argus.server.service.SessionService;
import com.fasterxml.jackson.databind.ObjectMapper;

// Foto do momento para o dashboard se remontar ao abrir ou recarregar a página.
// Fica fora das rotas de cliente, então exige o login do professor quando ele está ligado.
@RestController
@RequestMapping("/api/dashboard")
public class DashboardController {

	// Sessão que nunca foi encerrada (testes, queda de máquina) não reaparece para sempre.
	private static final long MAX_SESSION_AGE_HOURS = 12;
	private static final List<String> TECHNICAL = List.of("heartbeat", "plugin_scan", "vision_frame");

	private final SessionService sessions;
	private final EventRepository events;
	private final LiveStateService liveState;
	private final ObjectMapper mapper = new ObjectMapper();

	public DashboardController(SessionService sessions, EventRepository events, LiveStateService liveState) {
		this.sessions = sessions;
		this.events = events;
		this.liveState = liveState;
	}

	@GetMapping("/snapshot")
	public List<Map<String, Object>> snapshot() {
		LocalDateTime oldest = LocalDateTime.now().minusHours(MAX_SESSION_AGE_HOURS);
		List<Map<String, Object>> result = new ArrayList<>();

		for (SessionEntity s : sessions.findAllActive()) {
			if (s.getExam().isClosed() || s.getStartedAt() == null || s.getStartedAt().isBefore(oldest)) continue;

			LiveStateService.State live = liveState.get(s.getSessionUuid());
			long now = System.currentTimeMillis();

			Map<String, Object> card = new LinkedHashMap<>();
			card.put("student", s.getStudent().getName());
			card.put("exam", s.getExam().getCode());
			card.put("session", s.getSessionUuid());
			card.put("studentStart", millis(sessions.timerStart(s)));
			card.put("examStart", millis(s.getExam().getStartedAt()));
			// idades (e não horários) para não depender do relógio do navegador
			card.put("pluginAge", age(now, live == null ? 0 : live.lastPlugin));
			card.put("heartbeatAge", age(now, live == null ? 0 : live.lastHeartbeat));
			card.put("visionAge", age(now, live == null ? 0 : live.lastVision));

			List<Event> history = new ArrayList<>();
			for (EventEntity e : events.findTop20BySessionAndTypeNotInOrderByReceivedAtDesc(s, TECHNICAL)) {
				Event parsed = parse(e.getRaw());
				if (parsed != null) history.add(parsed);
			}
			Collections.reverse(history); // do mais antigo para o mais novo
			card.put("events", history);

			// alertas não entram no limite dos 20 eventos: ficam fixos no cartão
			List<Event> alerts = new ArrayList<>();
			for (EventEntity e : events.findBySessionAndTypeOrderByReceivedAtAsc(s, "plugin_suspect")) {
				Event parsed = parse(e.getRaw());
				if (parsed == null) continue;
				parsed.setPlugins(null); // a lista de plugins é grande e o cartão não usa
				alerts.add(parsed);
			}
			card.put("alerts", alerts);

			String ip = live == null ? null : live.ip;
			if (ip == null && !history.isEmpty()) ip = history.get(history.size() - 1).getIp();
			card.put("ip", ip);

			String frame = live == null ? null : live.lastFrame;
			if (frame == null) { // servidor reiniciou: usa o último frame gravado
				frame = events.findFirstBySessionAndTypeOrderByReceivedAtDesc(s, "vision_frame")
						.map(e -> parse(e.getRaw()))
						.map(Event::getImage)
						.orElse(null);
			}
			card.put("frame", frame);

			result.add(card);
		}
		return result;
	}

	private Event parse(String raw) {
		try {
			return mapper.readValue(raw, Event.class);
		} catch (Exception e) {
			return null;
		}
	}

	private static Long millis(LocalDateTime time) {
		return time == null ? null : time.atZone(ZoneId.systemDefault()).toInstant().toEpochMilli();
	}

	private static Long age(long now, long last) {
		return last == 0 ? null : now - last;
	}
}
