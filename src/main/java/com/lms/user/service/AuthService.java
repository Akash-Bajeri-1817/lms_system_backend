package com.lms.user.service;

import com.lms.exception.BusinessValidationException;
import com.lms.exception.ConflictException;
import com.lms.exception.ForbiddenOperationException;
import com.lms.exception.UnauthorizedException;
import com.lms.notification.service.EmailService;
import com.lms.notification.service.EmailTemplateService;
import com.lms.user.dto.*;
import com.lms.user.entity.PasswordResetToken;
import com.lms.user.entity.RefreshToken;
import com.lms.user.entity.Role;
import com.lms.user.entity.User;
import com.lms.user.repository.PasswordResetTokenRepository;
import com.lms.user.repository.RefreshTokenRepository;
import com.lms.user.repository.UserRepository;
import com.lms.user.security.JwtService;
import com.lms.user.security.TokenHashUtil;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.security.authentication.AuthenticationManager;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

import java.time.LocalDateTime;
import java.time.temporal.ChronoUnit;
import java.util.Locale;

/**
 * Handles registration, login, DB-backed refresh token rotation, logout, and password reset.
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class AuthService {

    private final UserRepository userRepository;
    private final RefreshTokenRepository refreshTokenRepository;
    private final PasswordResetTokenRepository passwordResetTokenRepository;
    private final PasswordEncoder passwordEncoder;
    private final JwtService jwtService;
    private final AuthenticationManager authenticationManager;
    private final EmailService emailService;
    private final EmailTemplateService templateService;

    @Value("${application.security.password-reset-expiration:1800000}")
    private long passwordResetExpirationMs = 1800000L;

    @Transactional
    public AuthResponse register(RegisterRequest request) {
        String normalizedEmail = normalizeEmail(request.getEmail());

        if (userRepository.existsByEmailIgnoreCase(normalizedEmail)) {
            throw new ConflictException("Email already registered");
        }

        User user = User.builder()
                .firstName(request.getFirstName().trim())
                .lastName(request.getLastName().trim())
                .email(normalizedEmail)
                .password(passwordEncoder.encode(request.getPassword()))
                .role(Role.STUDENT)
                .enabled(true)
                .build();

        User saved = userRepository.save(user);
        AuthResponse response = issueTokenPair(saved);

        schedulePostCommitEmail(
                saved.getEmail(),
                "Welcome to LMS Platform!",
                templateService.welcomeEmail(saved.getFirstName())
        );

        return response;
    }

    @Transactional
    public AuthResponse login(LoginRequest request) {
        String normalizedEmail = normalizeEmail(request.getEmail());

        authenticationManager.authenticate(
                new UsernamePasswordAuthenticationToken(normalizedEmail, request.getPassword())
        );

        User user = userRepository.findByEmailIgnoreCase(normalizedEmail)
                .orElseThrow(() -> new UnauthorizedException("Invalid email or password"));

        return issueTokenPair(user);
    }

    @Transactional(noRollbackFor = UnauthorizedException.class)
    public AuthResponse refreshToken(RefreshTokenRequest request) {
        String tokenHash = TokenHashUtil.sha256Hex(request.getRefreshToken().trim());

        RefreshToken stored = refreshTokenRepository.findByTokenHash(tokenHash)
                .orElseThrow(() -> new UnauthorizedException("Invalid refresh token"));

        if (stored.isRevoked()) {
            // Reuse of a rotated/revoked token indicates potential compromise: revoke all user sessions.
            refreshTokenRepository.revokeAllActiveByUserId(stored.getUser().getId());
            log.warn("Refresh token reuse detected for userId={}", stored.getUser().getId());
            throw new UnauthorizedException("Refresh token has been revoked");
        }

        if (stored.isExpired()) {
            stored.setRevoked(true);
            refreshTokenRepository.save(stored);
            throw new UnauthorizedException("Refresh token has expired — please login again");
        }

        User user = stored.getUser();
        if (!user.isEnabled()) {
            throw new ForbiddenOperationException("Your account has been disabled");
        }

        stored.setRevoked(true);
        refreshTokenRepository.save(stored);

        return issueTokenPair(user);
    }

    @Transactional
    public void logout(RefreshTokenRequest request) {
        String tokenHash = TokenHashUtil.sha256Hex(request.getRefreshToken().trim());
        refreshTokenRepository.findByTokenHash(tokenHash).ifPresent(token -> {
            if (!token.isRevoked()) {
                token.setRevoked(true);
                refreshTokenRepository.save(token);
            }
        });
    }

    @Transactional
    public void forgotPassword(ForgotPasswordRequest request) {
        String normalizedEmail = normalizeEmail(request.getEmail());

        userRepository.findByEmailIgnoreCase(normalizedEmail)
                .filter(User::isEnabled)
                .ifPresent(user -> {
                    passwordResetTokenRepository.invalidateAllActiveByUserId(user.getId());

                    String rawToken = TokenHashUtil.generateOpaqueToken();
                    PasswordResetToken resetToken = PasswordResetToken.builder()
                            .tokenHash(TokenHashUtil.sha256Hex(rawToken))
                            .user(user)
                            .expiresAt(LocalDateTime.now().plus(passwordResetExpirationMs, ChronoUnit.MILLIS))
                            .used(false)
                            .build();

                    passwordResetTokenRepository.save(resetToken);

                    schedulePostCommitEmail(
                            user.getEmail(),
                            "Reset Your LMS Platform Password",
                            templateService.passwordResetEmail(user.getFirstName(), rawToken)
                    );
                });
    }

    @Transactional
    public void resetPassword(ResetPasswordRequest request) {
        String tokenHash = TokenHashUtil.sha256Hex(request.getToken().trim());

        PasswordResetToken resetToken = passwordResetTokenRepository.findByTokenHash(tokenHash)
                .orElseThrow(() -> new BusinessValidationException("Invalid or expired password reset token"));

        if (resetToken.isUsed() || resetToken.isExpired()) {
            throw new BusinessValidationException("Invalid or expired password reset token");
        }

        User user = resetToken.getUser();
        user.setPassword(passwordEncoder.encode(request.getNewPassword()));
        userRepository.save(user);

        resetToken.setUsed(true);
        passwordResetTokenRepository.save(resetToken);

        refreshTokenRepository.revokeAllActiveByUserId(user.getId());
    }

    private AuthResponse issueTokenPair(User user) {
        String accessToken = jwtService.generateToken(user);
        String rawRefreshToken = TokenHashUtil.generateOpaqueToken();

        RefreshToken refreshToken = RefreshToken.builder()
                .tokenHash(TokenHashUtil.sha256Hex(rawRefreshToken))
                .user(user)
                .expiresAt(LocalDateTime.now().plus(jwtService.getRefreshTokenExpirationMs(), ChronoUnit.MILLIS))
                .revoked(false)
                .build();

        refreshTokenRepository.save(refreshToken);

        return AuthResponse.builder()
                .accessToken(accessToken)
                .refreshToken(rawRefreshToken)
                .tokenType("Bearer")
                .expiresInSeconds(jwtService.getAccessTokenExpirationSeconds())
                .userId(user.getId())
                .email(user.getEmail())
                .firstName(user.getFirstName())
                .lastName(user.getLastName())
                .role(user.getRole().name())
                .build();
    }

    private String normalizeEmail(String email) {
        return email.trim().toLowerCase(Locale.ROOT);
    }

    private void schedulePostCommitEmail(String to, String subject, String htmlBody) {
        if (TransactionSynchronizationManager.isSynchronizationActive()) {
            TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                @Override
                public void afterCommit() {
                    emailService.sendEmail(to, subject, htmlBody);
                }
            });
        } else {
            emailService.sendEmail(to, subject, htmlBody);
        }
    }
}
