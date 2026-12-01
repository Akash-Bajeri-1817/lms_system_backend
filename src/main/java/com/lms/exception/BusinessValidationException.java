package com.lms.exception;

import org.springframework.http.HttpStatus;

/**
 * Thrown when input or domain business rules are violated.
 */
public class BusinessValidationException extends LmsException {

    public BusinessValidationException(String message) {
        super(HttpStatus.BAD_REQUEST, message);
    }
}
