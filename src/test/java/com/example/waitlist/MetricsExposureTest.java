package com.example.waitlist;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import org.junit.jupiter.api.Test;
import org.springframework.boot.micrometer.metrics.test.autoconfigure.AutoConfigureMetrics;
import org.springframework.test.context.TestPropertySource;

/** 관리 포트를 따로 열지 않고 지표를 노출해도, 서비스 포트에서는 로그인한 사용자도 읽지 못한다. */
@AutoConfigureMetrics
@TestPropertySource(properties = "management.endpoints.web.exposure.include=health,prometheus")
class MetricsExposureTest extends ApiTestSupport {

	@Test
	void 서비스_포트에서는_지표를_보여주지_않는다() throws Exception {
		String operator = signupAndLogin("operator@test.com", "OPERATOR");

		mockMvc.perform(get("/actuator/prometheus")).andExpect(status().isUnauthorized());
		mockMvc.perform(get("/actuator/prometheus").header("Authorization", bearer(operator)))
				.andExpect(status().isForbidden());
		mockMvc.perform(get("/actuator/health")).andExpect(status().isOk());
	}

}
