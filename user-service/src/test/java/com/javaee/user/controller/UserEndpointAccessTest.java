package com.javaee.user.controller;

import com.javaee.common.config.security.JwtAuthenticationFilter;
import com.javaee.common.utils.JwtUtils;
import com.javaee.user.config.SecurityConfig;
import com.javaee.user.entity.User;
import com.javaee.user.service.UserService;
import com.javaee.user.vo.UserVO;
import jakarta.servlet.Filter;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Import;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.context.junit.jupiter.web.SpringJUnitWebConfig;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.context.WebApplicationContext;
import org.springframework.web.servlet.config.annotation.EnableWebMvc;

import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * 谁能看到用户的邮箱和手机号。走真实的安全配置和令牌解析，只替换业务层。
 */
@SpringJUnitWebConfig(UserEndpointAccessTest.Config.class)
@TestPropertySource(properties = "jwt.secret=aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa")
class UserEndpointAccessTest {

    @Configuration
    @EnableWebMvc
    @Import({SecurityConfig.class, JwtAuthenticationFilter.class, JwtUtils.class, UserController.class})
    static class Config {
        @Bean
        UserService userService() {
            return mock(UserService.class);
        }
    }

    @Autowired
    private WebApplicationContext context;
    @Autowired
    private JwtUtils jwt;
    @Autowired
    private UserService users;

    private MockMvc mvc;

    @BeforeEach
    void aliceExists() {
        mvc = MockMvcBuilders.webAppContextSetup(context)
                .addFilters(context.getBean("springSecurityFilterChain", Filter.class)).build();
        UserVO shown = new UserVO();
        shown.setId(7L);
        shown.setUsername("alice");
        shown.setEmail("alice@example.test");
        when(users.getUserById(7L)).thenReturn(shown);
        User stored = new User();
        stored.setId(7L);
        stored.setUsername("alice");
        stored.setEmail("alice@example.test");
        when(users.getUserByUsername("alice")).thenReturn(stored);
    }

    @Test
    void nobodyCanLookUpUsersWithoutLoggingIn() throws Exception {
        mvc.perform(get("/api/users/7")).andExpect(status().isForbidden());
        mvc.perform(get("/api/users/lookup").param("username", "alice")).andExpect(status().isForbidden());
    }

    @Test
    void loggingInRegisteringAndRefreshingStayOpen() throws Exception {
        mvc.perform(post("/api/users/login").contentType("application/json").content("{}")).andExpect(status().isOk());
        mvc.perform(post("/api/users/register").contentType("application/json").content("{}")).andExpect(status().isOk());
        mvc.perform(post("/api/users/refresh").param("refreshToken", "x")).andExpect(status().isOk());
    }

    @Test
    void otherUsersSeeOnlyTheNameNotTheContactDetails() throws Exception {
        as(8L, "USER", get("/api/users/7")).andExpect(jsonPath("$.data.username").value("alice"))
                .andExpect(jsonPath("$.data.email").doesNotExist());
        as(8L, "USER", get("/api/users/lookup").param("username", "alice")).andExpect(jsonPath("$.data.id").value(7))
                .andExpect(jsonPath("$.data.email").doesNotExist());
    }

    @Test
    void theUserThemselvesAndAdminsSeeEverything() throws Exception {
        as(7L, "USER", get("/api/users/7")).andExpect(jsonPath("$.data.email").value("alice@example.test"));
        as(1L, "admin", get("/api/users/7")).andExpect(jsonPath("$.data.email").value("alice@example.test"));
    }

    private ResultActions as(Long userId, String role, MockHttpServletRequestBuilder request) throws Exception {
        return mvc.perform(request.header("Authorization", "Bearer " + jwt.generateToken(userId, "someone", role)))
                .andExpect(status().isOk());
    }
}
