package com.javaee.user.service;

import com.javaee.common.exception.BusinessException;
import com.javaee.common.utils.JwtUtils;
import com.javaee.user.dto.RegisterDTO;
import com.javaee.user.mapper.UserMapper;
import com.javaee.user.service.impl.UserServiceImpl;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;

import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;

class UserServiceImplTest {

    private final UserServiceImpl service = new UserServiceImpl(
            mock(UserMapper.class), new BCryptPasswordEncoder(4), new JwtUtils("a".repeat(32)));

    @ParameterizedTest
    @ValueSource(strings = {"admin", "Admin", "admin "})
    void theAdminNameCannotBeRegistered(String username) {
        RegisterDTO registration = new RegisterDTO();
        registration.setUsername(username);
        registration.setPassword("whatever-1");
        registration.setEmail("someone@example.test");
        registration.setPhone("13800000000");

        assertThatThrownBy(() -> service.register(registration)).isInstanceOf(BusinessException.class);
    }
}
