package com.lms.exception;

import org.springframework.http.HttpStatus;

/**
 * Thrown when a requested domain entity does not exist.
 */
public class ResourceNotFoundException extends LmsException {

    public ResourceNotFoundException(String message) {
        super(HttpStatus.NOT_FOUND, message);
    }
}
