package com.example.waitlist.slot;

import java.time.Duration;
import java.util.List;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.Supplier;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

import com.example.waitlist.global.page.PageParams;
import com.github.benmanes.caffeine.cache.Cache;
import com.github.benmanes.caffeine.cache.Caffeine;

import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.binder.cache.CaffeineCacheMetrics;

/**
 * 회차 목록의 페이지를 앱 메모리에 둔다. 점유 수와 대기 수는 담지 않는다.
 *
 * <p>회차를 만들거나 바꾸면 커밋한 뒤에 비운다. 다른 앱 인스턴스에서 바꾼 내용은 만료 시간이 지나야 보인다.
 */
@Component
public class SlotListCache {

	// 커서는 호출하는 쪽이 정하므로 페이지 수에 상한을 둔다
	private static final int MAX_PAGES = 100;

	private final Cache<Key, List<SlotInfo>> pages;

	// 비우기 전에 읽기 시작한 요청이 이전 내용을 뒤늦게 담아도, 키가 달라 다시 읽히지 않는다
	private final AtomicLong version = new AtomicLong();

	SlotListCache(@Value("${app.slot-list-cache.ttl-ms}") long ttlMillis, MeterRegistry meterRegistry) {
		this.pages = Caffeine.newBuilder()
				.maximumSize(MAX_PAGES)
				.expireAfterWrite(Duration.ofMillis(ttlMillis))
				.recordStats()
				.build();
		CaffeineCacheMetrics.monitor(meterRegistry, pages, "slotList");
	}

	/** 담아 둔 페이지가 없으면 {@code loader}로 읽어 담는다. 같은 페이지를 동시에 요청해도 한 번만 읽는다. */
	List<SlotInfo> get(PageParams page, Supplier<List<SlotInfo>> loader) {
		String cursor = page.cursor() == null || page.cursor().isBlank() ? "" : page.cursor();
		return pages.get(new Key(version.get(), cursor, page.size()), key -> loader.get());
	}

	/** 지금 트랜잭션이 커밋되면 비운다. 커밋 전에 비우면 다른 요청이 이전 내용을 다시 담을 수 있다. */
	void clearAfterCommit() {
		TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
			@Override
			public void afterCommit() {
				clear();
			}
		});
	}

	public void clear() {
		version.incrementAndGet();
		pages.invalidateAll();
	}

	private record Key(long version, String cursor, int size) {
	}

}
