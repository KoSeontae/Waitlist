package com.example.waitlist.global.lock;

import org.redisson.Redisson;
import org.redisson.api.RedissonClient;
import org.redisson.config.Config;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

@Configuration
class RedisLockConfig {

	@Bean(destroyMethod = "shutdown")
	RedissonClient redissonClient(@Value("${app.lock.redis-address}") String address,
			@Value("${app.lock.watchdog-timeout-ms}") long watchdogTimeoutMillis) {
		Config config = new Config();
		config.setLockWatchdogTimeout(watchdogTimeoutMillis);
		config.useSingleServer().setAddress(address);
		return Redisson.create(config);
	}

}
