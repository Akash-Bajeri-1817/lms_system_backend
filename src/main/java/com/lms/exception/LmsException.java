package com.lms.exception;

import lombok.Getter;
import org.springframework.http.HttpStatus;

/**
 * Base domain exception carrying an HTTP status code for uniform API error responses.
 */
@Getter
public abstract class LmsException extends RuntimeException {

    private final HttpStatus status;

    protected LmsException(HttpStatus status, String message) {
        super(message);
        this.status = status;
    }

    protected LmsException(HttpStatus status, String message, Throwable cause) {
        super(message, cause);
        this.status = status;
    }
}
