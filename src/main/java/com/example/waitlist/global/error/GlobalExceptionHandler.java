package com.example.waitlist.global.error;

import org.springframework.dao.ConcurrencyFailureException;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.http.ResponseEntity;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;

@RestControllerAdvice
public class GlobalExceptionHandler {

	@ExceptionHandler(BusinessException.class)
	ResponseEntity<ErrorResponse> handleBusiness(BusinessException e) {
		return respond(e.getErrorCode());
	}

	@ExceptionHandler({ MethodArgumentNotValidException.class, HttpMessageNotReadableException.class })
	ResponseEntity<ErrorResponse> handleInvalidRequest(Exception e) {
		return respond(ErrorCode.VALIDATION_FAILED);
	}

	@ExceptionHandler(DataIntegrityViolationException.class)
	ResponseEntity<ErrorResponse> handleDataIntegrity(DataIntegrityViolationException e) {
		return respond(ErrorCode.CONFLICT);
	}

	/** DB 교착이나 잠금 실패처럼 다른 요청과 충돌해 처리하지 못한 경우다. */
	@ExceptionHandler(ConcurrencyFailureException.class)
	ResponseEntity<ErrorResponse> handleConcurrencyFailure(ConcurrencyFailureException e) {
		return respond(ErrorCode.SLOT_BUSY);
	}

	private ResponseEntity<ErrorResponse> respond(ErrorCode code) {
		return ResponseEntity.status(code.getStatus()).body(ErrorResponse.of(code));
	}

}
