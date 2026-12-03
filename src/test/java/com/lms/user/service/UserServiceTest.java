package com.lms.user.service;

import com.lms.exception.BusinessValidationException;
import com.lms.user.dto.ChangePasswordRequest;
import com.lms.user.dto.UpdateProfileRequest;
import com.lms.user.dto.UserProfileResponse;
import com.lms.user.entity.Role;
import com.lms.user.entity.User;
import com.lms.user.repository.RefreshTokenRepository;
import com.lms.user.repository.UserRepository;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.crypto.password.PasswordEncoder;

import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
class UserServiceTest {

    @Mock private UserRepository userRepository;
    @Mock private RefreshTokenRepository refreshTokenRepository;
    @Mock private PasswordEncoder passwordEncoder;

    private UserService userService;
    private User user;

    @BeforeEach
    void setUp() {
        userService = new UserService(userRepository, refreshTokenRepository, passwordEncoder);
        user = User.builder()
                .id(5L)
                .email("user@lms.com")
                .firstName("John")
                .lastName("Doe")
                .password("encoded-old")
                .role(Role.STUDENT)
                .enabled(true)
                .build();

        SecurityContextHolder.getContext().setAuthentication(
                new UsernamePasswordAuthenticationToken("user@lms.com", null)
        );
    }

    @AfterEach
    void tearDown() {
        SecurityContextHolder.clearContext();
    }

    @Test
    void getMyProfile_returnsCurrentUserDetails() {
        when(userRepository.findByEmailIgnoreCase("user@lms.com")).thenReturn(Optional.of(user));

        UserProfileResponse profile = userService.getMyProfile();

        assertThat(profile.getId()).isEqualTo(5L);
        assertThat(profile.getEmail()).isEqualTo("user@lms.com");
        assertThat(profile.getFirstName()).isEqualTo("John");
        assertThat(profile.getRole()).isEqualTo("STUDENT");
    }

    @Test
    void updateMyProfile_trimsAndPersistsNames() {
        when(userRepository.findByEmailIgnoreCase("user@lms.com")).thenReturn(Optional.of(user));
        when(userRepository.save(user)).thenReturn(user);

        UpdateProfileRequest req = new UpdateProfileRequest();
        req.setFirstName("  Jane  ");
        req.setLastName("  Smith ");

        UserProfileResponse updated = userService.updateMyProfile(req);

        assertThat(updated.getFirstName()).isEqualTo("Jane");
        assertThat(updated.getLastName()).isEqualTo("Smith");
    }

    @Test
    void changePassword_wrongCurrentPassword_throwsBusinessValidation() {
        when(userRepository.findByEmailIgnoreCase("user@lms.com")).thenReturn(Optional.of(user));
        when(passwordEncoder.matches("wrong", "encoded-old")).thenReturn(false);

        ChangePasswordRequest req = new ChangePasswordRequest();
        req.setCurrentPassword("wrong");
        req.setNewPassword("newPass123");

        assertThatThrownBy(() -> userService.changePassword(req))
                .isInstanceOf(BusinessValidationException.class)
                .hasMessage("Current password is incorrect");
        verify(userRepository, never()).save(any());
    }

    @Test
    void changePassword_sameAsCurrentPassword_throwsBusinessValidation() {
        when(userRepository.findByEmailIgnoreCase("user@lms.com")).thenReturn(Optional.of(user));
        when(passwordEncoder.matches("oldPass123", "encoded-old")).thenReturn(true);

        ChangePasswordRequest req = new ChangePasswordRequest();
        req.setCurrentPassword("oldPass123");
        req.setNewPassword("oldPass123");

        assertThatThrownBy(() -> userService.changePassword(req))
                .isInstanceOf(BusinessValidationException.class)
                .hasMessage("New password must be different from current password");
    }

    @Test
    void changePassword_valid_updatesHashAndRevokesRefreshTokens() {
        when(userRepository.findByEmailIgnoreCase("user@lms.com")).thenReturn(Optional.of(user));
        when(passwordEncoder.matches("oldPass123", "encoded-old")).thenReturn(true);
        when(passwordEncoder.matches("newPass123", "encoded-old")).thenReturn(false);
        when(passwordEncoder.encode("newPass123")).thenReturn("encoded-new");

        ChangePasswordRequest req = new ChangePasswordRequest();
        req.setCurrentPassword("oldPass123");
        req.setNewPassword("newPass123");

        userService.changePassword(req);

        assertThat(user.getPassword()).isEqualTo("encoded-new");
        verify(userRepository).save(user);
        verify(refreshTokenRepository).revokeAllActiveByUserId(5L);
    }
}
