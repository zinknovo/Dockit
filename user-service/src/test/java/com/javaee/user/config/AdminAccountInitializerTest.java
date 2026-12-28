package com.javaee.user.config;

import com.javaee.user.entity.User;
import com.javaee.user.mapper.UserMapper;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class AdminAccountInitializerTest {

    private final UserMapper users = mock(UserMapper.class);
    private final BCryptPasswordEncoder encoder = new BCryptPasswordEncoder(4);

    @Test
    void createsTheAdminWhenThereIsNone() {
        start("a-new-password");

        ArgumentCaptor<User> created = ArgumentCaptor.forClass(User.class);
        verify(users).insert(created.capture());
        assertThat(created.getValue().getUsername()).isEqualTo("admin");
        assertThat(created.getValue().getRole()).isEqualTo("admin");
        assertThat(encoder.matches("a-new-password", created.getValue().getPassword())).isTrue();
    }

    @Test
    void replacesThePublicDefaultPassword() {
        existing("admin", "admin123");

        start("a-new-password");

        ArgumentCaptor<User> updated = ArgumentCaptor.forClass(User.class);
        verify(users).updateById(updated.capture());
        assertThat(updated.getValue().getId()).isEqualTo(1L);
        assertThat(encoder.matches("a-new-password", updated.getValue().getPassword())).isTrue();
    }

    @Test
    void refusesToStartWhileThePublicPasswordIsStillInUse() {
        existing("admin", "admin123");

        assertThatThrownBy(() -> start("")).isInstanceOf(IllegalStateException.class).hasMessageContaining("ADMIN_PASSWORD");
    }

    @Test
    void refusesThePublicPasswordAsTheConfiguredOne() {
        assertThatThrownBy(() -> start("admin123")).isInstanceOf(IllegalStateException.class);
        verifyNothingWritten();
    }

    @Test
    void leavesAPasswordThatAlreadyMatchesAlone() {
        existing("admin", "a-new-password");

        start("a-new-password");

        verifyNothingWritten();
    }

    @Test
    void startsWithoutTouchingAnythingWhenNoPasswordIsConfigured() {
        start("");
        existing("admin", "chosen-by-the-owner");
        start("");

        verifyNothingWritten();
    }

    @Test
    void neverTakesOverAnOrdinaryAccountNamedAdmin() {
        existing("USER", "someone-else");

        start("a-new-password");

        verifyNothingWritten();
    }

    private void start(String configuredPassword) {
        new AdminAccountInitializer(users, encoder, configuredPassword).init();
    }

    private void existing(String role, String password) {
        User user = new User();
        user.setId(1L);
        user.setUsername("admin");
        user.setRole(role);
        user.setPassword(encoder.encode(password));
        when(users.selectByUsername("admin")).thenReturn(user);
    }

    private void verifyNothingWritten() {
        verify(users, never()).insert(any(User.class));
        verify(users, never()).updateById(any(User.class));
    }
}
