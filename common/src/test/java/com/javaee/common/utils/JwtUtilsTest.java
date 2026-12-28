package com.javaee.common.utils;

import com.javaee.common.exception.TokenException;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class JwtUtilsTest {

    private final JwtUtils jwt = new JwtUtils("a".repeat(32));

    @Test
    void aTokenCarriesTheUserItWasIssuedFor() {
        String token = jwt.generateToken(7L, "alice", "admin");

        assertThat(jwt.validateToken(token)).isTrue();
        assertThat(jwt.getUserId(token)).isEqualTo(7L);
        assertThat(jwt.getUsername(token)).isEqualTo("alice");
        assertThat(jwt.getRole(token)).isEqualTo("admin");
    }

    @Test
    void aTokenSignedWithAnotherKeyIsRejected() {
        String forged = new JwtUtils("b".repeat(32)).generateToken(7L, "alice", "admin");

        assertThat(jwt.validateToken(forged)).isFalse();
        assertThatThrownBy(() -> jwt.parseToken(forged)).isInstanceOf(TokenException.class);
    }

    @ParameterizedTest
    @ValueSource(strings = {"", "too-short"})
    void aMissingOrShortSecretStopsTheServiceFromStarting(String secret) {
        assertThatThrownBy(() -> new JwtUtils(secret))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("JWT_SECRET");
    }
}
