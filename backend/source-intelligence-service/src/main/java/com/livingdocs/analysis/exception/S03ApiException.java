package com.livingdocs.analysis.exception;

import java.util.Objects;
import lombok.Getter;

@Getter
public class S03ApiException extends RuntimeException {

	private final S03ErrorCode errorCode;

	public S03ApiException(S03ErrorCode errorCode, String detail) {
		super(Objects.requireNonNull(detail, "detail"));
		this.errorCode = Objects.requireNonNull(errorCode, "errorCode");
	}
}
