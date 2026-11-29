package com.example.waitlist.global.concurrency;

import java.lang.annotation.Documented;
import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

import org.springframework.dao.ConcurrencyFailureException;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.resilience.annotation.Retryable;

/**
 * 동시 변경 때문에 실패한 트랜잭션을 새 트랜잭션에서 처음부터 다시 실행한다. 재시도는 트랜잭션 바깥에서 동작하므로
 * {@code @Transactional} 서비스 메서드에 함께 붙인다.
 *
 * <p>버전 충돌과 DB 교착({@link ConcurrencyFailureException}) 외에 제약 위반도 다시 실행한다. 같은 요청이 동시에 오면
 * 커밋 전에 유니크 제약에 먼저 걸리는데, 다시 읽으면 이미 처리된 상태를 보고 올바른 응답을 줄 수 있다.
 */
@Documented
@Target(ElementType.METHOD)
@Retention(RetentionPolicy.RUNTIME)
@Retryable(includes = { ConcurrencyFailureException.class, DataIntegrityViolationException.class },
		maxRetriesString = "${app.concurrency.max-retries:10}",
		delayString = "${app.concurrency.retry-delay-ms:10}",
		jitterString = "${app.concurrency.retry-delay-ms:10}",
		multiplier = 2,
		maxDelayString = "${app.concurrency.max-retry-delay-ms:200}")
public @interface RetryOnConflict {
}
