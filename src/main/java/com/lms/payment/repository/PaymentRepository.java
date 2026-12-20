package com.lms.payment.repository;

import com.lms.payment.entity.Payment;
import com.lms.payment.entity.PaymentStatus;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.EntityGraph;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;

import java.math.BigDecimal;
import java.util.List;
import java.util.Optional;

@Repository
public interface PaymentRepository extends JpaRepository<Payment, Long> {

    @EntityGraph(attributePaths = {"course", "course.instructor", "student"})
    Optional<Payment> findByRazorpayOrderId(String orderId);

    @EntityGraph(attributePaths = {"course", "student"})
    List<Payment> findByStudentId(Long studentId);

    @EntityGraph(attributePaths = {"course", "student"})
    Page<Payment> findByStudentId(Long studentId, Pageable pageable);

    @EntityGraph(attributePaths = {"course", "student"})
    Page<Payment> findByCourseId(Long courseId, Pageable pageable);

    Optional<Payment> findFirstByStudentIdAndCourseIdAndStatusOrderByCreatedAtDesc(
            Long studentId, Long courseId, PaymentStatus status);

    boolean existsByStudentIdAndCourseIdAndStatus(
            Long studentId, Long courseId, PaymentStatus status);

    boolean existsByCourseId(Long courseId);

    long countByStatus(PaymentStatus status);

    @Query("SELECT COALESCE(SUM(p.amount), 0) FROM Payment p WHERE p.status = :status")
    BigDecimal sumAmountByStatus(@Param("status") PaymentStatus status);
}
