package com.example.waitlist;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.mock.env.MockEnvironment;

import com.example.waitlist.global.security.JwtProvider;

/** 배포(prod)에서는 개발용 비밀키로 시작하지 못하는지 확인한다. */
class JwtSecretGuardTest extends ApiTestSupport {

	@Value("${app.jwt.secret}")
	String configuredSecret;

	@Test
	void 배포에서는_개발용_비밀키로_시작하지_못한다() {
		MockEnvironment prod = new MockEnvironment();
		prod.setActiveProfiles("prod");

		assertThatThrownBy(() -> new JwtProvider(JwtProvider.DEV_SECRET, 60, prod))
				.isInstanceOf(IllegalStateException.class);
		assertThatCode(() -> new JwtProvider("another-secret-for-production-0123456789abcdef", 60, prod))
				.doesNotThrowAnyException();
	}

	@Test
	void 로컬에서는_개발용_비밀키를_쓸_수_있다() {
		assertThatCode(() -> new JwtProvider(JwtProvider.DEV_SECRET, 60, new MockEnvironment()))
				.doesNotThrowAnyException();
	}

	@Test
	void 설정_파일의_기본값과_가드가_막는_값이_같다() {
		assertThat(configuredSecret).isEqualTo(JwtProvider.DEV_SECRET);
	}

}
