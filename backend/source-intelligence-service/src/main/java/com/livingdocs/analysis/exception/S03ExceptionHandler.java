package com.livingdocs.analysis.exception;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.ConstraintViolationException;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ProblemDetail;
import org.springframework.http.ResponseEntity;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.web.HttpRequestMethodNotSupportedException;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.bind.MissingServletRequestParameterException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.method.annotation.HandlerMethodValidationException;
import org.springframework.web.method.annotation.MethodArgumentTypeMismatchException;

@Slf4j
@RestControllerAdvice
@RequiredArgsConstructor
public class S03ExceptionHandler {

	private static final MediaType PROBLEM_JSON = MediaType.APPLICATION_PROBLEM_JSON;

	private final S03ApiProblems problems;

	@ExceptionHandler(S03ApiException.class)
	public ResponseEntity<ProblemDetail> handleApiException(S03ApiException ex, HttpServletRequest request) {
		ResponseEntity.BodyBuilder builder = ResponseEntity
				.status(ex.getErrorCode().getStatus())
				.contentType(PROBLEM_JSON)
				.cacheControl(CacheControl.noStore());
		if (ex.getErrorCode() == S03ErrorCode.UNAUTHENTICATED) {
			builder.header(HttpHeaders.WWW_AUTHENTICATE, "Bearer");
		}
		return builder.body(problems.create(request, ex.getErrorCode(), ex.getMessage()));
	}

	@ExceptionHandler({
			MethodArgumentNotValidException.class,
			HttpMessageNotReadableException.class,
			MethodArgumentTypeMismatchException.class,
			ConstraintViolationException.class,
			MissingServletRequestParameterException.class,
			HandlerMethodValidationException.class
	})
	public ResponseEntity<ProblemDetail> handleBadRequest(Exception ex, HttpServletRequest request) {
		return ResponseEntity
				.status(HttpStatus.BAD_REQUEST)
				.contentType(PROBLEM_JSON)
				.cacheControl(CacheControl.noStore())
				.body(problems.create(request, S03ErrorCode.INVALID_REQUEST, "Invalid request parameters."));
	}

	@ExceptionHandler(HttpRequestMethodNotSupportedException.class)
	public ResponseEntity<ProblemDetail> handleMethodNotAllowed(
			HttpRequestMethodNotSupportedException ex,
			HttpServletRequest request) {
		return ResponseEntity
				.status(HttpStatus.METHOD_NOT_ALLOWED)
				.contentType(PROBLEM_JSON)
				.cacheControl(CacheControl.noStore())
				.body(problems.create(request, HttpStatus.METHOD_NOT_ALLOWED,
						"METHOD_NOT_ALLOWED", "HTTP method is not supported for this endpoint."));
	}

	@ExceptionHandler(Exception.class)
	public ResponseEntity<ProblemDetail> handleUnexpected(Exception ex, HttpServletRequest request) {
		log.error("Unhandled S03 API error", ex);
		return ResponseEntity
				.status(HttpStatus.INTERNAL_SERVER_ERROR)
				.contentType(PROBLEM_JSON)
				.cacheControl(CacheControl.noStore())
				.body(problems.create(request, S03ErrorCode.INTERNAL_ERROR, "An internal error occurred."));
	}
}
