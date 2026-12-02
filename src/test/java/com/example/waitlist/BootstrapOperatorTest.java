package com.example.waitlist;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.context.TestPropertySource;

import com.example.waitlist.global.time.DbTime;
import com.example.waitlist.user.BootstrapOperator;
import com.example.waitlist.user.UserRepository;

/** 환경 변수로 정한 운영자만 운영자가 되고, 같은 설정으로 다시 시작해도 계정이 늘거나 바뀌지 않는지 확인한다. */
@TestPropertySource(properties = { "app.bootstrap-operator.email=boss@test.com",
		"app.bootstrap-operator.password=long-enough-password", "app.bootstrap-operator.name=사장" })
class BootstrapOperatorTest extends ApiTestSupport {

	@Autowired
	BootstrapOperator bootstrapOperator;

	@Autowired
	UserRepository userRepository;

	@Autowired
	PasswordEncoder passwordEncoder;

	@Autowired
	DbTime dbTime;

	@Test
	void 정한_운영자가_만들어지고_로그인해_운영자_기능을_쓴다() throws Exception {
		bootstrapOperator.ensureOperator();

		String body = mockMvc.perform(post("/auth/login").contentType(MediaType.APPLICATION_JSON)
				.content("{\"email\":\"boss@test.com\",\"password\":\"long-enough-password\"}"))
				.andExpect(status().isOk())
				.andReturn().getResponse().getContentAsString();
		String token = com.jayway.jsonpath.JsonPath.read(body, "$.accessToken");
		mockMvc.perform(get("/operator/slots").header("Authorization", bearer(token))).andExpect(status().isOk());
		assertThat(jdbc.queryForObject("SELECT role FROM users WHERE email = 'boss@test.com'", String.class))
				.isEqualTo("OPERATOR");
		assertThat(jdbc.queryForObject("SELECT password_hash FROM users WHERE email = 'boss@test.com'",
				String.class)).doesNotContain("long-enough-password");
	}

	@Test
	void 다시_실행해도_계정이_늘거나_바뀌지_않는다() {
		bootstrapOperator.ensureOperator();
		String hash = jdbc.queryForObject("SELECT password_hash FROM users WHERE email = 'boss@test.com'",
				String.class);

		bootstrapOperator.ensureOperator();

		assertThat(jdbc.queryForObject("SELECT count(*) FROM users", Integer.class)).isEqualTo(1);
		assertThat(jdbc.queryForObject("SELECT password_hash FROM users WHERE email = 'boss@test.com'",
				String.class)).isEqualTo(hash);
	}

	@Test
	void 이미_일반_사용자로_가입한_이메일은_운영자로_바꾸지_않는다() throws Exception {
		signup("boss@test.com", "USER");

		bootstrapOperator.ensureOperator();

		assertThat(jdbc.queryForObject("SELECT role FROM users WHERE email = 'boss@test.com'", String.class))
				.isEqualTo("USER");
	}

	@Test
	void 이메일을_정하지_않으면_아무것도_만들지_않는다() {
		new BootstrapOperator(userRepository, passwordEncoder, dbTime, "", "", "운영자").ensureOperator();

		assertThat(jdbc.queryForObject("SELECT count(*) FROM users", Integer.class)).isZero();
	}

	@Test
	void 암호가_짧으면_시작하지_못한다() {
		BootstrapOperator weak = new BootstrapOperator(userRepository, passwordEncoder, dbTime, "boss@test.com",
				"short", "운영자");

		assertThatThrownBy(weak::ensureOperator).isInstanceOf(IllegalStateException.class);
		assertThat(jdbc.queryForObject("SELECT count(*) FROM users", Integer.class)).isZero();
	}

}
