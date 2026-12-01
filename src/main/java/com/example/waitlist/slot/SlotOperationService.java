package com.example.waitlist.slot;

import java.time.Instant;

import org.springframework.stereotype.Service;

import com.example.waitlist.global.concurrency.SlotGate;
import com.example.waitlist.global.error.BusinessException;
import com.example.waitlist.global.error.ErrorCode;
import com.example.waitlist.notification.NotificationType;
import com.example.waitlist.notification.Notifier;
import com.example.waitlist.slot.SlotDtos.SlotResponse;
import com.example.waitlist.slot.SlotDtos.SlotUpdateRequest;
import com.example.waitlist.waitlist.SuccessionService;
import com.example.waitlist.waitlist.WaitlistEntryRepository;
import com.example.waitlist.waitlist.WaitlistStatus;

import lombok.RequiredArgsConstructor;

@Service
@RequiredArgsConstructor
public class SlotOperationService {

	private final SlotService slotService;
	private final SuccessionService successionService;
	private final WaitlistEntryRepository waitlistEntryRepository;
	private final Notifier notifier;
	private final SlotGate slotGate;
	private final SlotListCache slotListCache;

	public SlotResponse block(Long slotId, Long operatorId) {
		return slotGate.execute(slotId, () -> blockInTurn(slotId, operatorId));
	}

	private SlotResponse blockInTurn(Long slotId, Long operatorId) {
		Slot slot = lockOwnedSlot(slotId, operatorId);
		slot.block();
		slotListCache.clearAfterCommit();
		return slotService.toResponse(slot);
	}

	public SlotResponse unblock(Long slotId, Long operatorId) {
		return slotGate.execute(slotId, () -> unblockInTurn(slotId, operatorId));
	}

	private SlotResponse unblockInTurn(Long slotId, Long operatorId) {
		Slot slot = lockOwnedSlot(slotId, operatorId);
		slot.unblock();
		slotListCache.clearAfterCommit();
		successionService.fillVacancies(slot);
		return slotService.toResponse(slot);
	}

	public SlotResponse update(Long slotId, Long operatorId, SlotUpdateRequest request) {
		return slotGate.execute(slotId, () -> updateInTurn(slotId, operatorId, request));
	}

	private SlotResponse updateInTurn(Long slotId, Long operatorId, SlotUpdateRequest request) {
		Slot slot = lockOwnedSlot(slotId, operatorId);

		int capacity = valueOr(request.capacity(), slot.getCapacity());
		int acceptLimitMin = valueOr(request.acceptLimitMin(), slot.getAcceptLimitMin());
		int waitlistLimit = valueOr(request.waitlistLimit(), slot.getWaitlistLimit());
		int cancelBeforeMin = valueOr(request.cancelBeforeMin(), slot.getCancelBeforeMin());
		int offerStopBeforeMin = valueOr(request.offerStopBeforeMin(), slot.getOfferStopBeforeMin());
		if (cancelBeforeMin < offerStopBeforeMin) {
			throw new BusinessException(ErrorCode.INVALID_SLOT_SETTINGS);
		}

		boolean capacityChanged = capacity != slot.getCapacity();
		Instant previousOfferStopAt = slot.offerStopAt();
		slot.updateSettings(capacity, acceptLimitMin, waitlistLimit, cancelBeforeMin, offerStopBeforeMin);
		slotListCache.clearAfterCommit();
		// 대기 항목을 읽기 전에 바꿔야 읽어 둔 이전 값이 다시 저장되지 않는다
		if (!slot.offerStopAt().equals(previousOfferStopAt)) {
			waitlistEntryRepository.moveOfferStop(slotId, slot.offerStopAt());
		}

		if (capacityChanged) {
			if (slotService.findSeats(slotId).getOccupied() > capacity) {
				slot.blockForOverCapacity();
			}
			else {
				slot.releaseOverCapacity();
			}
		}
		if (slot.offerStopAt().isBefore(previousOfferStopAt)) {
			shortenOfferedExpiry(slot);
		}
		successionService.fillVacancies(slot);
		return slotService.toResponse(slot);
	}

	private void shortenOfferedExpiry(Slot slot) {
		Instant offerStopAt = slot.offerStopAt();
		waitlistEntryRepository.findBySlotIdAndStatus(slot.getId(), WaitlistStatus.OFFERED).stream()
				.filter(entry -> entry.getExpiresAt().isAfter(offerStopAt))
				.forEach(entry -> {
					// 수락은 회차를 잠그지 않으므로, 엔티티를 저장하지 않고 아직 OFFERED일 때만 줄인다
					if (waitlistEntryRepository.shortenExpiryIfOffered(entry.getId(), offerStopAt) == 1) {
						notifier.notify(entry.getUser().getId(), NotificationType.OFFER_DEADLINE_CHANGED, slot.getId(),
								entry.getId());
					}
				});
	}

	private Slot lockOwnedSlot(Long slotId, Long operatorId) {
		Slot slot = slotService.lockSlot(slotId);
		if (!slot.getOwner().getId().equals(operatorId)) {
			throw new BusinessException(ErrorCode.FORBIDDEN);
		}
		return slot;
	}

	private static int valueOr(Integer value, int current) {
		return value != null ? value : current;
	}

}
