package com.example.waitlist.user;

import java.nio.charset.StandardCharsets;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Component;

import com.example.waitlist.global.time.DbTime;

import lombok.extern.slf4j.Slf4j;

/**
 * 환경 변수로 정한 운영자 1명을 앱이 시작할 때 만든다. 회원가입으로는 운영자가 될 수 없으므로, 운영자는 이 방법으로만
 * 생긴다. 이미 있는 계정은 바꾸지 않고, 이메일을 정하지 않으면 아무것도 하지 않는다.
 */
@Slf4j
@Component
public class BootstrapOperator implements ApplicationRunner {

	private final UserRepository userRepository;
	private final PasswordEncoder passwordEncoder;
	private final DbTime dbTime;
	private final String email;
	private final String password;
	private final String name;

	public BootstrapOperator(UserRepository userRepository, PasswordEncoder passwordEncoder, DbTime dbTime,
			@Value("${app.bootstrap-operator.email}") String email,
			@Value("${app.bootstrap-operator.password}") String password,
			@Value("${app.bootstrap-operator.name}") String name) {
		this.userRepository = userRepository;
		this.passwordEncoder = passwordEncoder;
		this.dbTime = dbTime;
		this.email = email;
		this.password = password;
		this.name = name;
	}

	@Override
	public void run(ApplicationArguments args) {
		ensureOperator();
	}

	public void ensureOperator() {
		if (email.isBlank()) {
			return;
		}
		// BCrypt는 72바이트까지만 읽는다
		if (password.length() < 8 || password.getBytes(StandardCharsets.UTF_8).length > 72) {
			throw new IllegalStateException("app.bootstrap-operator.password는 8자 이상, 72바이트 이하여야 합니다");
		}
		User existing = userRepository.findByEmail(email).orElse(null);
		if (existing != null) {
			if (existing.getRole() != Role.OPERATOR) {
				log.warn("운영자로 정한 이메일이 이미 일반 사용자로 가입돼 있어 바꾸지 않습니다");
			}
			return;
		}
		try {
			userRepository.save(User.create(email, passwordEncoder.encode(password), name, null, Role.OPERATOR,
					dbTime.now()));
			log.info("운영자 계정을 만들었습니다");
		}
		catch (DataIntegrityViolationException e) {
			// 앱이 여러 개 동시에 시작해 다른 쪽이 먼저 만들었다
			log.info("운영자 계정이 이미 만들어져 있습니다");
		}
	}

}
