package com.example.waitlist;

import static org.assertj.core.api.Assertions.assertThat;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.JdbcTemplate;

import com.jayway.jsonpath.JsonPath;

/**
 * 실제 서버로 보내야 확인되는 상태 코드. MockMvc는 서버가 오류 화면으로 넘어가는 단계를 거치지 않아, 권한이 없는 요청이
 * 403으로 보이는지 여기서 확인한다.
 */
@Import(TestcontainersConfiguration.class)
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
class ErrorStatusOnRealServerTest {

	@LocalServerPort
	int port;

	@Autowired
	JdbcTemplate jdbc;

	@Test
	void 일반_사용자가_운영자_API를_호출하면_403이다() throws Exception {
		jdbc.execute("TRUNCATE notification, reservation, waitlist_entry, slot, users RESTART IDENTITY CASCADE");
		send("POST", "/auth/signup", null, "{\"email\":\"user@test.com\",\"password\":\"password1234\",\"name\":\"n\"}");
		String token = JsonPath.read(
				send("POST", "/auth/login", null, "{\"email\":\"user@test.com\",\"password\":\"password1234\"}").body(),
				"$.accessToken");

		assertThat(send("GET", "/operator/slots", token, null).statusCode()).isEqualTo(403);
		assertThat(send("GET", "/slots", token, null).statusCode()).isEqualTo(200);
		jdbc.execute("TRUNCATE users RESTART IDENTITY CASCADE");
	}

	@Test
	void 토큰이_없으면_401이다() throws Exception {
		assertThat(send("GET", "/slots", null, null).statusCode()).isEqualTo(401);
		assertThat(send("GET", "/operator/slots", null, null).statusCode()).isEqualTo(401);
	}

	private HttpResponse<String> send(String method, String path, String token, String body) throws Exception {
		HttpRequest.Builder request = HttpRequest.newBuilder(URI.create("http://localhost:" + port + path))
				.header("Content-Type", "application/json")
				.method(method, body == null ? HttpRequest.BodyPublishers.noBody()
						: HttpRequest.BodyPublishers.ofString(body));
		if (token != null) {
			request.header("Authorization", "Bearer " + token);
		}
		try (HttpClient client = HttpClient.newHttpClient()) {
			return client.send(request.build(), HttpResponse.BodyHandlers.ofString());
		}
	}

}
