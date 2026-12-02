package com.example.waitlist.notification;

import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Configuration;
import org.springframework.scheduling.annotation.EnableScheduling;
import org.springframework.scheduling.annotation.Scheduled;

import lombok.RequiredArgsConstructor;

@Configuration
@EnableScheduling
@ConditionalOnProperty(name = "app.scheduler.enabled", havingValue = "true", matchIfMissing = true)
@RequiredArgsConstructor
public class SmsDispatchScheduler {

	private final SmsDispatcher smsDispatcher;

	@Scheduled(fixedDelayString = "${app.scheduler.sms-interval-ms:5000}")
	public void dispatch() {
		smsDispatcher.dispatchPending();
	}

}
