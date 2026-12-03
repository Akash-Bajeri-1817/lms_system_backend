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
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.security.authentication.AuthenticationManager;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.crypto.password.PasswordEncoder;

import java.time.LocalDateTime;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
class AuthServiceTest {

    @Mock private UserRepository userRepository;
    @Mock private RefreshTokenRepository refreshTokenRepository;
    @Mock private PasswordResetTokenRepository passwordResetTokenRepository;
    @Mock private PasswordEncoder passwordEncoder;
    @Mock private JwtService jwtService;
    @Mock private AuthenticationManager authenticationManager;
    @Mock private EmailService emailService;

    private AuthService authService;
    private User activeUser;

    @BeforeEach
    void setUp() {
        authService = new AuthService(
                userRepository,
                refreshTokenRepository,
                passwordResetTokenRepository,
                passwordEncoder,
                jwtService,
                authenticationManager,
                emailService,
                new EmailTemplateService()
        );

        activeUser = User.builder()
                .id(10L)
                .email("student@lms.com")
                .firstName("Akash")
                .lastName("Sharma")
                .password("hashed-password")
                .role(Role.STUDENT)
                .enabled(true)
                .build();
    }

    @Test
    void register_normalizesEmailHashesRefreshTokenAndReturnsPair() {
        RegisterRequest req = new RegisterRequest();
        req.setFirstName("  Akash ");
        req.setLastName(" Sharma ");
        req.setEmail("  Student@LMS.com ");
        req.setPassword("secret123");

        when(userRepository.existsByEmailIgnoreCase("student@lms.com")).thenReturn(false);
        when(passwordEncoder.encode("secret123")).thenReturn("encoded-pw");
        when(userRepository.save(any(User.class))).thenAnswer(inv -> {
            User u = inv.getArgument(0);
            u.setId(10L);
            return u;
        });
        when(jwtService.generateToken(any(User.class))).thenReturn("jwt-access-token");
        when(jwtService.getAccessTokenExpirationSeconds()).thenReturn(900L);
        when(jwtService.getRefreshTokenExpirationMs()).thenReturn(604_800_000L);

        AuthResponse response = authService.register(req);

        assertThat(response.getAccessToken()).isEqualTo("jwt-access-token");
        assertThat(response.getRefreshToken()).isNotBlank();
        assertThat(response.getTokenType()).isEqualTo("Bearer");
        assertThat(response.getEmail()).isEqualTo("student@lms.com");
        assertThat(response.getFirstName()).isEqualTo("Akash");
        assertThat(response.getRole()).isEqualTo("STUDENT");

        ArgumentCaptor<RefreshToken> rtCaptor = ArgumentCaptor.forClass(RefreshToken.class);
        verify(refreshTokenRepository).save(rtCaptor.capture());
        assertThat(rtCaptor.getValue().getTokenHash())
                .isEqualTo(TokenHashUtil.sha256Hex(response.getRefreshToken()));

        verify(emailService).sendEmail(eq("student@lms.com"), anyString(), anyString());
    }

    @Test
    void register_duplicateEmail_throwsConflictException() {
        RegisterRequest req = new RegisterRequest();
        req.setFirstName("A");
        req.setLastName("B");
        req.setEmail("dup@lms.com");
        req.setPassword("password123");

        when(userRepository.existsByEmailIgnoreCase("dup@lms.com")).thenReturn(true);

        assertThatThrownBy(() -> authService.register(req))
                .isInstanceOf(ConflictException.class)
                .hasMessage("Email already registered");
        verify(userRepository, never()).save(any());
    }

    @Test
    void login_normalizesEmailAndIssuesTokenPair() {
        LoginRequest req = new LoginRequest();
        req.setEmail("  STUDENT@LMS.COM ");
        req.setPassword("secret123");

        when(userRepository.findByEmailIgnoreCase("student@lms.com"))
                .thenReturn(Optional.of(activeUser));
        when(jwtService.generateToken(activeUser)).thenReturn("jwt-token");
        when(jwtService.getAccessTokenExpirationSeconds()).thenReturn(900L);
        when(jwtService.getRefreshTokenExpirationMs()).thenReturn(604_800_000L);

        AuthResponse response = authService.login(req);

        verify(authenticationManager).authenticate(
                new UsernamePasswordAuthenticationToken("student@lms.com", "secret123"));
        assertThat(response.getAccessToken()).isEqualTo("jwt-token");
        assertThat(response.getRefreshToken()).isNotBlank();
    }

    @Test
    void refreshToken_validToken_rotatesOldTokenAndIssuesNewPair() {
        String raw = "raw-refresh-token";
        RefreshToken stored = RefreshToken.builder()
                .id(1L)
                .tokenHash(TokenHashUtil.sha256Hex(raw))
                .user(activeUser)
                .expiresAt(LocalDateTime.now().plusDays(5))
                .revoked(false)
                .build();

        when(refreshTokenRepository.findByTokenHash(TokenHashUtil.sha256Hex(raw)))
                .thenReturn(Optional.of(stored));
        when(jwtService.generateToken(activeUser)).thenReturn("new-jwt");
        when(jwtService.getAccessTokenExpirationSeconds()).thenReturn(900L);
        when(jwtService.getRefreshTokenExpirationMs()).thenReturn(604_800_000L);

        RefreshTokenRequest req = new RefreshTokenRequest();
        req.setRefreshToken(raw);

        AuthResponse response = authService.refreshToken(req);

        assertThat(stored.isRevoked()).isTrue();
        assertThat(response.getAccessToken()).isEqualTo("new-jwt");
        assertThat(response.getRefreshToken()).isNotEqualTo(raw);
        verify(refreshTokenRepository, times(2)).save(any(RefreshToken.class));
    }

    @Test
    void refreshToken_revokedTokenReuse_revokesAllUserTokensAndThrowsUnauthorized() {
        String raw = "reused-token";
        RefreshToken stored = RefreshToken.builder()
                .id(2L)
                .tokenHash(TokenHashUtil.sha256Hex(raw))
                .user(activeUser)
                .expiresAt(LocalDateTime.now().plusDays(5))
                .revoked(true)
                .build();

        when(refreshTokenRepository.findByTokenHash(TokenHashUtil.sha256Hex(raw)))
                .thenReturn(Optional.of(stored));

        RefreshTokenRequest req = new RefreshTokenRequest();
        req.setRefreshToken(raw);

        assertThatThrownBy(() -> authService.refreshToken(req))
                .isInstanceOf(UnauthorizedException.class)
                .hasMessage("Refresh token has been revoked");

        verify(refreshTokenRepository).revokeAllActiveByUserId(10L);
    }

    @Test
    void refreshToken_expiredToken_marksRevokedAndThrowsUnauthorized() {
        String raw = "expired-token";
        RefreshToken stored = RefreshToken.builder()
                .id(3L)
                .tokenHash(TokenHashUtil.sha256Hex(raw))
                .user(activeUser)
                .expiresAt(LocalDateTime.now().minusMinutes(1))
                .revoked(false)
                .build();

        when(refreshTokenRepository.findByTokenHash(TokenHashUtil.sha256Hex(raw)))
                .thenReturn(Optional.of(stored));

        RefreshTokenRequest req = new RefreshTokenRequest();
        req.setRefreshToken(raw);

        assertThatThrownBy(() -> authService.refreshToken(req))
                .isInstanceOf(UnauthorizedException.class);
        assertThat(stored.isRevoked()).isTrue();
        verify(refreshTokenRepository).save(stored);
    }

    @Test
    void refreshToken_disabledUser_throwsForbidden() {
        activeUser.setEnabled(false);
        String raw = "valid-for-disabled";
        RefreshToken stored = RefreshToken.builder()
                .id(4L)
                .tokenHash(TokenHashUtil.sha256Hex(raw))
                .user(activeUser)
                .expiresAt(LocalDateTime.now().plusDays(1))
                .revoked(false)
                .build();

        when(refreshTokenRepository.findByTokenHash(TokenHashUtil.sha256Hex(raw)))
                .thenReturn(Optional.of(stored));

        RefreshTokenRequest req = new RefreshTokenRequest();
        req.setRefreshToken(raw);

        assertThatThrownBy(() -> authService.refreshToken(req))
                .isInstanceOf(ForbiddenOperationException.class);
    }

    @Test
    void logout_revokesTokenIfActive() {
        String raw = "logout-token";
        RefreshToken stored = RefreshToken.builder()
                .id(5L)
                .tokenHash(TokenHashUtil.sha256Hex(raw))
                .user(activeUser)
                .expiresAt(LocalDateTime.now().plusDays(1))
                .revoked(false)
                .build();

        when(refreshTokenRepository.findByTokenHash(TokenHashUtil.sha256Hex(raw)))
                .thenReturn(Optional.of(stored));

        RefreshTokenRequest req = new RefreshTokenRequest();
        req.setRefreshToken(raw);
        authService.logout(req);

        assertThat(stored.isRevoked()).isTrue();
        verify(refreshTokenRepository).save(stored);
    }

    @Test
    void forgotPassword_unknownEmail_doesNotLeakOrSendEmail() {
        ForgotPasswordRequest req = new ForgotPasswordRequest();
        req.setEmail("missing@lms.com");

        when(userRepository.findByEmailIgnoreCase("missing@lms.com")).thenReturn(Optional.empty());

        authService.forgotPassword(req);

        verifyNoInteractions(passwordResetTokenRepository, emailService);
    }

    @Test
    void resetPassword_validToken_updatesPasswordMarksUsedAndRevokesSessions() {
        String raw = "reset-token-123";
        PasswordResetToken resetToken = PasswordResetToken.builder()
                .id(7L)
                .tokenHash(TokenHashUtil.sha256Hex(raw))
                .user(activeUser)
                .expiresAt(LocalDateTime.now().plusMinutes(15))
                .used(false)
                .build();

        when(passwordResetTokenRepository.findByTokenHash(TokenHashUtil.sha256Hex(raw)))
                .thenReturn(Optional.of(resetToken));
        when(passwordEncoder.encode("newPassword123")).thenReturn("new-hash");

        ResetPasswordRequest req = new ResetPasswordRequest();
        req.setToken(raw);
        req.setNewPassword("newPassword123");

        authService.resetPassword(req);

        assertThat(activeUser.getPassword()).isEqualTo("new-hash");
        assertThat(resetToken.isUsed()).isTrue();
        verify(userRepository).save(activeUser);
        verify(passwordResetTokenRepository).save(resetToken);
        verify(refreshTokenRepository).revokeAllActiveByUserId(10L);
    }

    @Test
    void resetPassword_usedToken_throwsBusinessValidation() {
        String raw = "used-token";
        PasswordResetToken resetToken = PasswordResetToken.builder()
                .id(8L)
                .tokenHash(TokenHashUtil.sha256Hex(raw))
                .user(activeUser)
                .expiresAt(LocalDateTime.now().plusMinutes(15))
                .used(true)
                .build();

        when(passwordResetTokenRepository.findByTokenHash(TokenHashUtil.sha256Hex(raw)))
                .thenReturn(Optional.of(resetToken));

        ResetPasswordRequest req = new ResetPasswordRequest();
        req.setToken(raw);
        req.setNewPassword("newPassword123");

        assertThatThrownBy(() -> authService.resetPassword(req))
                .isInstanceOf(BusinessValidationException.class);
        verify(userRepository, never()).save(any());
    }
}
