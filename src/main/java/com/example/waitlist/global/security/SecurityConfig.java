package com.example.waitlist.global.security;

import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.env.Environment;
import org.springframework.http.HttpStatus;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.http.SessionCreationPolicy;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.security.web.authentication.HttpStatusEntryPoint;
import org.springframework.security.web.authentication.UsernamePasswordAuthenticationFilter;
import org.springframework.security.web.util.matcher.RequestMatcher;

@Configuration
public class SecurityConfig {

	@Bean
	SecurityFilterChain securityFilterChain(HttpSecurity http, JwtProvider jwtProvider, Environment environment)
			throws Exception {
		// 지표는 따로 연 관리 포트로 들어온 요청에만 보여준다. 관리 포트는 밖에 공개하지 않는다
		RequestMatcher metricsOnManagementPort = request -> "/actuator/prometheus".equals(request.getRequestURI())
				&& isSeparateManagementPort(request.getLocalPort(), environment);

		http
				.csrf(csrf -> csrf.disable())
				.sessionManagement(session -> session.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
				.exceptionHandling(e -> e.authenticationEntryPoint(new HttpStatusEntryPoint(HttpStatus.UNAUTHORIZED)))
				.authorizeHttpRequests(auth -> auth
						.requestMatchers("/auth/**", "/actuator/health", "/v3/api-docs/**", "/swagger-ui/**",
								"/swagger-ui.html")
						.permitAll()
						// 권한이 없으면 서버가 오류 화면으로 넘어가며 응답하는데, 여기서 막히면 403이 401로 바뀐다
						.requestMatchers("/error").permitAll()
						.requestMatchers(metricsOnManagementPort).permitAll()
						.requestMatchers("/actuator/**").denyAll()
						.requestMatchers("/operator/**").hasRole("OPERATOR")
						.anyRequest().authenticated())
				.addFilterBefore(new JwtAuthenticationFilter(jwtProvider), UsernamePasswordAuthenticationFilter.class);
		return http.build();
	}

	// 실제로 연 포트는 앱이 뜬 뒤에 정해지므로 요청이 올 때 읽는다
	private static boolean isSeparateManagementPort(int port, Environment environment) {
		Integer management = environment.getProperty("local.management.port", Integer.class);
		return management != null && management == port
				&& !management.equals(environment.getProperty("local.server.port", Integer.class));
	}

	@Bean
	PasswordEncoder passwordEncoder() {
		return new BCryptPasswordEncoder();
	}

}
