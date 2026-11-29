package com.example.waitlist;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.util.ArrayList;
import java.util.List;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.transaction.IllegalTransactionStateException;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.transaction.support.TransactionTemplate;

import com.example.waitlist.notification.NotificationType;
import com.example.waitlist.notification.Notifier;
import com.example.waitlist.notification.SmsDispatcher;
import com.example.waitlist.notification.SmsSender;

class NotificationOutboxTest extends ApiTestSupport {

	@Autowired
	Notifier notifier;

	@Autowired
	SmsDispatcher smsDispatcher;

	@Autowired
	TransactionTemplate transactionTemplate;

	@MockitoBean
	SmsSender smsSender;

	String operator;
	String alice;

	@BeforeEach
	void setUpUsers() throws Exception {
		operator = signupAndLogin("operator@test.com", "OPERATOR");
		alice = signupAndLogin("alice@test.com", "USER");
		jdbc.update("UPDATE users SET phone = '010-1234-5678' WHERE email = 'alice@test.com'");
	}

	@Test
	void 상태_변경이_롤백되면_저장한_알림도_함께_사라진다() {
		Long userId = jdbc.queryForObject("SELECT id FROM users WHERE email = 'alice@test.com'", Long.class);

		transactionTemplate.executeWithoutResult(tx -> {
			notifier.notify(userId, NotificationType.RESERVATION_CONFIRMED, null, null);
			assertThat(notificationCount()).isEqualTo(1);
			tx.setRollbackOnly();
		});

		assertThat(notificationCount()).isZero();
	}

	@Test
	void 트랜잭션_밖에서는_알림을_저장할_수_없다() {
		assertThatThrownBy(() -> notifier.notify(1L, NotificationType.RESERVATION_CONFIRMED, null, null))
				.isInstanceOf(IllegalTransactionStateException.class);
	}

	@Test
	void 문자는_요청_중에_보내지_않고_발송_작업이_한_번만_보낸다() throws Exception {
		cancelByOperator();

		verifyNoInteractions(smsSender);
		assertThat(smsState()).isEqualTo("PENDING/0");

		assertThat(smsDispatcher.dispatchPending()).isEqualTo(1);
		assertThat(smsDispatcher.dispatchPending()).isZero();

		verify(smsSender, times(1)).send(any(), any());
		assertThat(smsState()).isEqualTo("SENT/0");
	}

	@Test
	void 문자를_보내는_동안에는_트랜잭션을_열지_않는다() throws Exception {
		List<Boolean> inTransaction = new ArrayList<>();
		doAnswer(invocation -> inTransaction.add(TransactionSynchronizationManager.isActualTransactionActive()))
				.when(smsSender).send(any(), any());
		cancelByOperator();

		smsDispatcher.dispatchPending();

		assertThat(inTransaction).containsExactly(false);
	}

	@Test
	void 발송에_계속_실패해도_예약_취소는_유지되고_실패로_기록된다() throws Exception {
		doThrow(new IllegalStateException("fail")).when(smsSender).send(any(), any());
		long reservationId = cancelByOperator();

		smsDispatcher.dispatchPending();

		assertThat(smsState()).isEqualTo("FAILED/3");
		assertThat(jdbc.queryForObject("SELECT status FROM reservation WHERE id = ?", String.class, reservationId))
				.isEqualTo("CANCELED");
	}

	private long cancelByOperator() throws Exception {
		long slotId = createSlot(operator, 1);
		long reservationId = idOf(mockMvc
				.perform(post("/slots/" + slotId + "/reservations").header("Authorization", bearer(alice)))
				.andExpect(status().isCreated())
				.andReturn().getResponse().getContentAsString());
		mockMvc.perform(delete("/operator/reservations/" + reservationId)
				.header("Authorization", bearer(operator))).andExpect(status().isNoContent());
		return reservationId;
	}

	private int notificationCount() {
		return jdbc.queryForObject("SELECT count(*) FROM notification", Integer.class);
	}

	private String smsState() {
		return jdbc.queryForObject("SELECT status || '/' || retry_count FROM notification WHERE channel = 'SMS'",
				String.class);
	}

}
