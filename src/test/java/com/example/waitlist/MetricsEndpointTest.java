package com.example.waitlist;

import static org.assertj.core.api.Assertions.assertThat;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.micrometer.metrics.test.autoconfigure.AutoConfigureMetrics;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalManagementPort;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.JdbcTemplate;

/** 지표를 별도 관리 포트에서만 토큰 없이 읽을 수 있고, 프로젝트 지표가 담기는지 확인한다. */
@Import(TestcontainersConfiguration.class)
@AutoConfigureMetrics
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT, properties = {
		"management.server.port=0", "management.endpoints.web.exposure.include=health,prometheus" })
class MetricsEndpointTest {

	@LocalServerPort
	int serverPort;

	@LocalManagementPort
	int managementPort;

	@Autowired
	JdbcTemplate jdbc;

	@Test
	void 관리_포트에서는_토큰_없이_지표를_읽는다() throws Exception {
		jdbc.execute("TRUNCATE notification, reservation, waitlist_entry, slot, users RESTART IDENTITY CASCADE");
		long userId = jdbc.queryForObject(
				"INSERT INTO users (email, password_hash, name, role) VALUES ('m@test.com', 'x', 'm', 'USER') RETURNING id",
				Long.class);
		jdbc.update("""
				INSERT INTO notification (user_id, type, channel, status)
				VALUES (?, 'RESERVATION_CANCELED_BY_OPERATOR', 'SMS', 'PENDING')
				""", userId);
		get(managementPort, "/actuator/health");
		get(serverPort, "/actuator/health");

		HttpResponse<String> response = get(managementPort, "/actuator/prometheus");

		assertThat(response.statusCode()).isEqualTo(200);
		assertThat(response.body())
				.contains("waitlist_slot_gate_waiting", "waitlist_slot_gate_rejected_total",
						"waitlist_slot_gate_wait_seconds_bucket", "hikaricp_connections_active",
						"jvm_memory_used_bytes", "application=\"waitlist\"")
				.containsPattern("cache_gets_total\\{[^}]*cache=\"slotList\"")
				.containsPattern("waitlist_sms_pending\\{[^}]*} 1\\.0")
				// 한 번도 일어나지 않은 결과도 0으로 보인다
				.containsPattern("waitlist_sweep_slots_total\\{[^}]*outcome=\"failed\"[^}]*} 0\\.0");
		jdbc.execute("TRUNCATE notification, users RESTART IDENTITY CASCADE");
	}

	@Test
	void 서비스_포트에서는_지표를_읽을_수_없다() throws Exception {
		assertThat(get(serverPort, "/actuator/prometheus").statusCode()).isEqualTo(401);
		assertThat(get(managementPort, "/actuator/health").statusCode()).isEqualTo(200);
	}

	private static HttpResponse<String> get(int port, String path) throws Exception {
		try (HttpClient client = HttpClient.newHttpClient()) {
			return client.send(HttpRequest.newBuilder(URI.create("http://localhost:" + port + path)).build(),
					HttpResponse.BodyHandlers.ofString());
		}
	}

}
