package com.lms.assessment.event;

/**
 * Domain event emitted when a student passes a published quiz so course completion can be evaluated.
 */
public record QuizPassedEvent(Long studentId, Long courseId) {
}
