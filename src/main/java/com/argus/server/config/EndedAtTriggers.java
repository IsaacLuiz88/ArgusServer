package com.argus.server.config;

import java.sql.Connection;

import javax.sql.DataSource;

import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

// Alterações feitas direto no banco ("update sessions set status = 'FINISHED'") não passam
// pelo Java, então quem preenche ended_at é o próprio banco:
//   FINISHED sem horário -> grava o momento do comando;  ACTIVE -> volta a ficar vazio.
// Linhas que já estavam encerradas sem horário não são alteradas (o momento real é desconhecido).
@Component
public class EndedAtTriggers implements ApplicationRunner {

	private static final String MYSQL = """
			CREATE TRIGGER argus_sessions_ended_at BEFORE UPDATE ON sessions FOR EACH ROW
			SET NEW.ended_at = CASE
			    WHEN NEW.status = 'ACTIVE' THEN NULL
			    WHEN NEW.status = 'FINISHED' AND OLD.status <> 'FINISHED' AND NEW.ended_at IS NULL THEN NOW(6)
			    ELSE NEW.ended_at
			END""";

	// No servidor online o relógio do banco é UTC: converte para o mesmo fuso que a aplicação grava.
	private static final String POSTGRES_FUNCTION = """
			CREATE OR REPLACE FUNCTION argus_sessions_ended_at() RETURNS trigger AS $$
			BEGIN
			    IF NEW.status = 'ACTIVE' THEN
			        NEW.ended_at := NULL;
			    ELSIF NEW.status = 'FINISHED' AND OLD.status <> 'FINISHED' AND NEW.ended_at IS NULL THEN
			        NEW.ended_at := now() AT TIME ZONE 'America/Recife';
			    END IF;
			    RETURN NEW;
			END $$ LANGUAGE plpgsql""";

	private final DataSource dataSource;

	public EndedAtTriggers(DataSource dataSource) {
		this.dataSource = dataSource;
	}

	@Override
	public void run(ApplicationArguments args) {
		try {
			String database;
			try (Connection connection = dataSource.getConnection()) {
				database = connection.getMetaData().getDatabaseProductName().toLowerCase();
			}
			JdbcTemplate jdbc = new JdbcTemplate(dataSource);
			if (database.contains("postgres")) {
				jdbc.execute(POSTGRES_FUNCTION);
				jdbc.execute("DROP TRIGGER IF EXISTS argus_sessions_ended_at ON sessions");
				jdbc.execute("CREATE TRIGGER argus_sessions_ended_at BEFORE UPDATE ON sessions "
						+ "FOR EACH ROW EXECUTE FUNCTION argus_sessions_ended_at()");
			} else {
				jdbc.execute("DROP TRIGGER IF EXISTS argus_sessions_ended_at");
				jdbc.execute(MYSQL);
			}
			System.out.println("[BANCO] trigger de ended_at instalado");
		} catch (Exception e) {
			// sem permissão para criar trigger: o sistema segue normal, só o update manual fica sem horário
			System.err.println("[BANCO] não foi possível instalar o trigger de ended_at: " + e.getMessage());
		}
	}
}
