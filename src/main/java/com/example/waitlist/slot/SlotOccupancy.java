package com.example.waitlist.slot;

import org.springframework.stereotype.Component;

import com.example.waitlist.reservation.ReservationRepository;
import com.example.waitlist.reservation.ReservationStatus;
import com.example.waitlist.waitlist.WaitlistEntryRepository;
import com.example.waitlist.waitlist.WaitlistStatus;

import lombok.RequiredArgsConstructor;

/** 예약·대기 행을 세어 현황을 만든다. 정원 판단에는 회차 행에 저장된 수를 쓴다. */
@Component
@RequiredArgsConstructor
public class SlotOccupancy {

	private final ReservationRepository reservationRepository;
	private final WaitlistEntryRepository waitlistEntryRepository;

	public int occupied(Long slotId) {
		return reservationRepository.countBySlotIdAndStatus(slotId, ReservationStatus.CONFIRMED)
				+ waitlistEntryRepository.countBySlotIdAndStatus(slotId, WaitlistStatus.OFFERED);
	}

	public int waiting(Long slotId) {
		return waitlistEntryRepository.countBySlotIdAndStatus(slotId, WaitlistStatus.WAITING);
	}

	public boolean hasActiveParticipation(Long slotId, Long userId) {
		return waitlistEntryRepository.existsActiveParticipation(slotId, userId);
	}

}
