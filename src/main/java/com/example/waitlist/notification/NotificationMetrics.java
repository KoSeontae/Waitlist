package com.example.waitlist.notification;

import org.springframework.stereotype.Component;

import io.micrometer.core.instrument.Gauge;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.binder.MeterBinder;
import lombok.RequiredArgsConstructor;

/** 아웃박스에 쌓인 문자 수를 지표로 내보낸다. 지표를 수집할 때마다 DB에서 센다. */
@Component
@RequiredArgsConstructor
class NotificationMetrics implements MeterBinder {

	private final NotificationRepository notificationRepository;

	@Override
	public void bindTo(MeterRegistry registry) {
		Gauge.builder("waitlist.sms.pending", notificationRepository, NotificationRepository::countPendingSms)
				.description("발송을 기다리는 문자 수")
				.register(registry);
	}

}
