package com.example.waitlist.slot;

import java.time.Instant;
import java.util.List;

import org.springframework.data.domain.PageRequest;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import com.example.waitlist.global.error.BusinessException;
import com.example.waitlist.global.error.ErrorCode;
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
	private final SlotOccupancy occupancy;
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
	public List<SlotResponse> listUpcoming(int limit) {
		return slotRepository.findByStartAtAfterOrderByStartAtAsc(dbTime.now(), PageRequest.of(0, limit)).stream()
				.map(this::toResponse)
				.toList();
	}

	@Transactional(readOnly = true)
	public List<SlotResponse> listOwned(Long ownerId) {
		return slotRepository.findByOwnerIdOrderByStartAtDesc(ownerId).stream().map(this::toResponse).toList();
	}

	public Slot findSlot(Long slotId) {
		return slotRepository.findById(slotId).orElseThrow(() -> new BusinessException(ErrorCode.SLOT_NOT_FOUND));
	}

	/**
	 * 회차의 좌석·대기·설정을 바꾸는 트랜잭션이 쓰는 조회(낙관적 락). 잠그지 않고 읽은 뒤, 커밋할 때 그 사이에 다른
	 * 트랜잭션이 같은 회차를 바꿨으면 실패한다. 버전을 먼저 읽어야 이후에 읽은 값이 바뀐 것을 잡을 수 있으므로, 다른
	 * 조회보다 먼저 호출한다. 호출하는 서비스 메서드에는 {@code @RetryOnConflict}를 붙인다.
	 */
	@Transactional(propagation = Propagation.MANDATORY)
	public Slot findSlotForChange(Long slotId) {
		return slotRepository.findByIdForChange(slotId)
				.orElseThrow(() -> new BusinessException(ErrorCode.SLOT_NOT_FOUND));
	}

	SlotResponse toResponse(Slot slot) {
		int occupied = occupancy.occupied(slot.getId());
		int waiting = occupancy.waiting(slot.getId());
		return new SlotResponse(slot.getId(), slot.getOwner().getId(), slot.getTitle(), slot.getStartAt(),
				slot.getCapacity(), slot.isBlocked() ? "BLOCKED" : "OPEN", slot.isBlockedManual(),
				slot.isBlockedOverCapacity(), occupied,
				Math.max(slot.getCapacity() - occupied, 0), waiting, slot.getAcceptLimitMin(),
				slot.getWaitlistLimit(), slot.getCancelBeforeMin(), slot.getOfferStopBeforeMin());
	}

	private static int valueOrDefault(Integer value, int defaultValue) {
		return value != null ? value : defaultValue;
	}

}
