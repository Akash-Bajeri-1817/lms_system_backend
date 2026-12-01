package com.lms.exception;

import org.springframework.http.HttpStatus;

/**
 * Thrown when an operation conflicts with existing state (e.g. duplicate enrollment or email).
 */
public class ConflictException extends LmsException {

    public ConflictException(String message) {
        super(HttpStatus.CONFLICT, message);
    }
}
