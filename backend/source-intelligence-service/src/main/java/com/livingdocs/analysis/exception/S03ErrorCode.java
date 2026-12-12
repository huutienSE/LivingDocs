package com.livingdocs.analysis.exception;

import lombok.Getter;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;

@Getter
@RequiredArgsConstructor
public enum S03ErrorCode {
	INVALID_REQUEST(HttpStatus.BAD_REQUEST, "INVALID_REQUEST"),
	UNAUTHENTICATED(HttpStatus.UNAUTHORIZED, "UNAUTHENTICATED"),
	FORBIDDEN(HttpStatus.FORBIDDEN, "FORBIDDEN"),
	ANALYSIS_JOB_NOT_FOUND(HttpStatus.NOT_FOUND, "ANALYSIS_JOB_NOT_FOUND"),
	DRIFT_ISSUE_NOT_FOUND(HttpStatus.NOT_FOUND, "DRIFT_ISSUE_NOT_FOUND"),
	REPOSITORY_NOT_FOUND(HttpStatus.NOT_FOUND, "REPOSITORY_NOT_FOUND"),
	AUTHORIZATION_SERVICE_UNAVAILABLE(HttpStatus.SERVICE_UNAVAILABLE, "AUTHORIZATION_SERVICE_UNAVAILABLE"),
	INTERNAL_ERROR(HttpStatus.INTERNAL_SERVER_ERROR, "INTERNAL_ERROR");

	private final HttpStatus status;
	private final String wireCode;
}
