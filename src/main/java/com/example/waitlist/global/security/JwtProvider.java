package com.example.waitlist.global.security;

import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.Date;

import javax.crypto.SecretKey;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.core.env.Environment;
import org.springframework.core.env.Profiles;
import org.springframework.stereotype.Component;

import com.example.waitlist.user.Role;

import io.jsonwebtoken.Claims;
import io.jsonwebtoken.Jwts;
import io.jsonwebtoken.security.Keys;

@Component
public class JwtProvider {

	/** application.yaml의 개발용 기본값. 배포(prod)에서는 이 값으로 시작하지 않는다. */
	public static final String DEV_SECRET = "local-dev-only-secret-change-me-0123456789abcdef";

	private final SecretKey key;
	private final long expirationMinutes;

	public JwtProvider(@Value("${app.jwt.secret}") String secret,
			@Value("${app.jwt.expiration-minutes}") long expirationMinutes, Environment environment) {
		if (DEV_SECRET.equals(secret) && environment.acceptsProfiles(Profiles.of("prod"))) {
			throw new IllegalStateException("배포(prod)에서는 개발용 JWT_SECRET을 쓸 수 없습니다. JWT_SECRET을 정하세요");
		}
		this.key = Keys.hmacShaKeyFor(secret.getBytes(StandardCharsets.UTF_8));
		this.expirationMinutes = expirationMinutes;
	}

	public String issue(Long userId, Role role) {
		Instant now = Instant.now();
		return Jwts.builder()
				.subject(String.valueOf(userId))
				.claim("role", role.name())
				.issuedAt(Date.from(now))
				.expiration(Date.from(now.plus(expirationMinutes, ChronoUnit.MINUTES)))
				.signWith(key)
				.compact();
	}

	public AuthUser parse(String token) {
		Claims claims = Jwts.parser().verifyWith(key).build().parseSignedClaims(token).getPayload();
		return new AuthUser(Long.valueOf(claims.getSubject()), Role.valueOf(claims.get("role", String.class)));
	}

}
