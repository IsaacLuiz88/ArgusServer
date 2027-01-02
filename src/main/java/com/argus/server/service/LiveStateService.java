package com.argus.server.service;

import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

import org.springframework.stereotype.Service;

// Último sinal de cada sessão, em memória: é o que o dashboard precisa para se remontar
// depois de recarregar a página. O histórico de eventos vem do banco; se o servidor
// reiniciar, isto se repovoa sozinho com os próximos heartbeats e frames.
@Service
public class LiveStateService {

	public static final class State {
		public volatile long lastPlugin;
		public volatile long lastHeartbeat;
		public volatile long lastVision;
		public volatile boolean cameraLost;
		public volatile String lastFrame;
		public volatile String ip;
	}

	private final Map<String, State> states = new ConcurrentHashMap<>();

	public void record(String sessionUuid, String type, String image, String ip) {
		if (sessionUuid == null || type == null) return;
		State s = states.computeIfAbsent(sessionUuid, k -> new State());
		long now = System.currentTimeMillis();
		if (type.toLowerCase().startsWith("vision")) {
			s.lastVision = now;
			if (image != null && !image.isBlank()) s.lastFrame = image;
		} else {
			s.lastPlugin = now;
			if ("heartbeat".equalsIgnoreCase(type)) s.lastHeartbeat = now;
		}
		if (ip != null) s.ip = ip;
	}

	/** Algum plugin deu sinal desde este instante? */
	public boolean anyPluginSince(long instant) {
		return states.values().stream().anyMatch(s -> s.lastPlugin >= instant);
	}

	public State get(String sessionUuid) {
		return states.get(sessionUuid);
	}

	public void forget(String sessionUuid) {
		states.remove(sessionUuid);
	}
}
