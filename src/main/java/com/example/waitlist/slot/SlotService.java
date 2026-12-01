package com.example.waitlist.slot;

import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.function.Function;
import java.util.stream.Collectors;

import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import com.example.waitlist.global.error.BusinessException;
import com.example.waitlist.global.error.ErrorCode;
import com.example.waitlist.global.page.Cursor;
import com.example.waitlist.global.page.CursorPage;
import com.example.waitlist.global.page.PageParams;
import com.example.waitlist.global.time.DbTime;
import com.example.waitlist.slot.SlotDtos.SlotCreateRequest;
import com.example.waitlist.slot.SlotDtos.SlotResponse;
import com.example.waitlist.user.UserRepository;

import lombok.RequiredArgsConstructor;

@Service
@RequiredArgsConstructor
public class SlotService {

	private static final int DEFAULT_ACCEPT_LIMIT_MIN = 30;
	private static final int DEFAULT_WAITLIST_LIMIT = 20;
	private static final int DEFAULT_CANCEL_BEFORE_MIN = 60;
	private static final int DEFAULT_OFFER_STOP_BEFORE_MIN = 0;

	private final SlotRepository slotRepository;
	private final UserRepository userRepository;
	private final DbTime dbTime;

	@Transactional
	public SlotResponse create(Long ownerId, SlotCreateRequest request) {
		int acceptLimitMin = valueOrDefault(request.acceptLimitMin(), DEFAULT_ACCEPT_LIMIT_MIN);
		int waitlistLimit = valueOrDefault(request.waitlistLimit(), DEFAULT_WAITLIST_LIMIT);
		int cancelBeforeMin = valueOrDefault(request.cancelBeforeMin(), DEFAULT_CANCEL_BEFORE_MIN);
		int offerStopBeforeMin = valueOrDefault(request.offerStopBeforeMin(), DEFAULT_OFFER_STOP_BEFORE_MIN);

		Instant now = dbTime.now();
		Instant offerStopAt = request.startAt().minusSeconds(offerStopBeforeMin * 60L);
		if (cancelBeforeMin < offerStopBeforeMin || !offerStopAt.isAfter(now)) {
			throw new BusinessException(ErrorCode.INVALID_SLOT_SETTINGS);
		}

		Slot slot = Slot.create(userRepository.getReferenceById(ownerId), request.title(), request.startAt(),
				request.capacity(), acceptLimitMin, waitlistLimit, cancelBeforeMin, offerStopBeforeMin, now);
		return toResponse(slotRepository.save(slot));
	}

	@Transactional(readOnly = true)
	public SlotResponse get(Long slotId) {
		return toResponse(findSlot(slotId));
	}

	@Transactional(readOnly = true)
	public CursorPage<SlotResponse> listUpcoming(PageParams page) {
		Cursor now = new Cursor(dbTime.now(), Long.MAX_VALUE);
		Cursor requested = page.cursorOr(now);
		// 앞 페이지를 본 뒤에 시작 시각이 지난 회차는 보여주지 않는다
		Cursor after = requested.time().isBefore(now.time()) ? now : requested;
		return CursorPage.of(slotRepository.findPageAfter(after.time(), after.id(), page.fetchLimit()), page,
				SlotService::position, this::toResponses);
	}

	@Transactional(readOnly = true)
	public CursorPage<SlotResponse> listOwned(Long ownerId, PageParams page) {
		Cursor before = page.cursorOr(Cursor.newest());
		return CursorPage.of(
				slotRepository.findOwnedPageBefore(ownerId, before.time(), before.id(), page.fetchLimit()), page,
				SlotService::position, this::toResponses);
	}

	public Slot findSlot(Long slotId) {
		return slotRepository.findById(slotId).orElseThrow(() -> new BusinessException(ErrorCode.SLOT_NOT_FOUND));
	}

	public SlotSeats findSeats(Long slotId) {
		return slotRepository.findSeats(slotId).orElseThrow(() -> new BusinessException(ErrorCode.SLOT_NOT_FOUND));
	}

	/**
	 * 회차 행을 잠그고 읽는다. 처리 순서를 정해야 하는 작업(승계, 거절, 대기 취소, 운영자 변경, 만료 처리)이 다른
	 * 조회보다 먼저 호출한다. 잠금 순서는 회차 다음 대기 항목이다.
	 */
	@Transactional(propagation = Propagation.MANDATORY)
	public Slot lockSlot(Long slotId) {
		return slotRepository.findByIdForUpdate(slotId)
				.orElseThrow(() -> new BusinessException(ErrorCode.SLOT_NOT_FOUND));
	}

	SlotResponse toResponse(Slot slot) {
		return toResponses(List.of(slot)).getFirst();
	}

	// 회차 수와 관계없이 SQL 1개로 점유·대기 수를 읽는다
	private List<SlotResponse> toResponses(List<Slot> slots) {
		if (slots.isEmpty()) {
			return List.of();
		}
		Map<Long, SlotCounts> counts = slotRepository.findCounts(slots.stream().map(Slot::getId).toList())
				.stream()
				.collect(Collectors.toMap(SlotCounts::getId, Function.identity()));
		return slots.stream().map(slot -> toResponse(slot, counts.get(slot.getId()))).toList();
	}

	private static SlotResponse toResponse(Slot slot, SlotCounts counts) {
		int occupied = counts.getOccupied();
		return new SlotResponse(slot.getId(), slot.getOwner().getId(), slot.getTitle(), slot.getStartAt(),
				slot.getCapacity(), slot.isBlocked() ? "BLOCKED" : "OPEN", slot.isBlockedManual(),
				slot.isBlockedOverCapacity(), occupied,
				Math.max(slot.getCapacity() - occupied, 0), counts.getWaiting(), slot.getAcceptLimitMin(),
				slot.getWaitlistLimit(), slot.getCancelBeforeMin(), slot.getOfferStopBeforeMin());
	}

	private static Cursor position(Slot slot) {
		return new Cursor(slot.getStartAt(), slot.getId());
	}

	private static int valueOrDefault(Integer value, int defaultValue) {
		return value != null ? value : defaultValue;
	}

}
