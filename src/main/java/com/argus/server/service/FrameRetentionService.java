package com.argus.server.service;

import java.time.LocalDateTime;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;

import com.argus.server.repository.EventRepository;

// Frames da webcam são de longe o maior volume do banco. Duas travas:
//  - argus.frames.save-interval-seconds: grava no máximo 1 frame por sessão a cada N segundos
//    (0 = grava todos). O dashboard continua recebendo todos ao vivo.
//  - argus.frames.retention-hours: apaga frames mais antigos que isso (0 = nunca apaga).
// Os demais eventos (teclado, foco, rosto etc.) nunca são apagados.
@Service
public class FrameRetentionService {

	private final EventRepository events;
	private final Map<String, Long> lastSaved = new ConcurrentHashMap<>();

	@Value("${argus.frames.save-interval-seconds:0}")
	private long saveIntervalSeconds;

	@Value("${argus.frames.retention-hours:24}")
	private long retentionHours;

	public FrameRetentionService(EventRepository events) {
		this.events = events;
	}

	public boolean shouldSave(String sessionUuid) {
		if (saveIntervalSeconds <= 0) return true;
		long now = System.currentTimeMillis();
		Long previous = lastSaved.get(sessionUuid);
		if (previous != null && now - previous < saveIntervalSeconds * 1000) return false;
		lastSaved.put(sessionUuid, now);
		return true;
	}

	@Scheduled(initialDelay = 30_000, fixedDelay = 600_000)
	public void purgeOldFrames() {
		if (retentionHours <= 0) return;
		int removed = events.deleteByTypeOlderThan("vision_frame", LocalDateTime.now().minusHours(retentionHours));
		if (removed > 0) {
			System.out.println("[FRAMES] " + removed + " frames com mais de " + retentionHours + "h apagados");
		}
	}
}
