package com.javaee.user.config;

import com.javaee.user.entity.User;
import com.javaee.user.mapper.UserMapper;
import jakarta.annotation.PostConstruct;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.stereotype.Component;

import java.time.LocalDateTime;

/**
 * 管理员账号由环境变量 ADMIN_PASSWORD 管理：没有就创建，密码对不上就改成它。
 * 建表脚本以前会插入一个密码公开的管理员（admin123），库里还留着这个密码时不允许启动。
 * 在 PostConstruct 里做，端口打开之前就处理完，旧密码没有可登录的窗口。
 */
@Slf4j
@Component
public class AdminAccountInitializer {

    public static final String USERNAME = "admin";
    private static final String ROLE = "admin";
    private static final String PUBLIC_DEFAULT_PASSWORD = "admin123";

    private final UserMapper userMapper;
    private final BCryptPasswordEncoder passwordEncoder;
    private final String password;

    public AdminAccountInitializer(UserMapper userMapper, BCryptPasswordEncoder passwordEncoder,
                                   @Value("${admin.password:}") String password) {
        this.userMapper = userMapper;
        this.passwordEncoder = passwordEncoder;
        this.password = password;
    }

    @PostConstruct
    public void init() {
        if (PUBLIC_DEFAULT_PASSWORD.equals(password)) {
            throw new IllegalStateException("ADMIN_PASSWORD 不能用公开的默认密码，请换一个");
        }
        User admin = userMapper.selectByUsername(USERNAME);
        if (password.isBlank()) {
            requireNoPublicPassword(admin);
        } else if (admin == null) {
            create();
        } else if (!ROLE.equalsIgnoreCase(admin.getRole())) {
            // 不接管普通用户的账号：对方手里的刷新令牌会跟着变成管理员的
            log.error("用户名 {} 被普通用户占用，没有创建管理员，需要先在数据库里处理: userId={}", USERNAME, admin.getId());
        } else if (!passwordEncoder.matches(password, admin.getPassword())) {
            updatePassword(admin.getId());
        }
    }

    private void requireNoPublicPassword(User admin) {
        if (admin == null) {
            log.warn("没有管理员账号。需要的话设置环境变量 ADMIN_PASSWORD 再重启，会自动创建 {}", USERNAME);
        } else if (passwordEncoder.matches(PUBLIC_DEFAULT_PASSWORD, admin.getPassword())) {
            throw new IllegalStateException("管理员 " + USERNAME + " 还在用公开的默认密码。"
                    + "设置环境变量 ADMIN_PASSWORD 再启动，会自动换成它");
        }
    }

    private void create() {
        User admin = new User();
        admin.setUsername(USERNAME);
        admin.setPassword(passwordEncoder.encode(password));
        admin.setEmail("admin@dockit.local");
        admin.setRole(ROLE);
        admin.setStatus(1);
        admin.setCreateTime(LocalDateTime.now());
        admin.setUpdateTime(LocalDateTime.now());
        try {
            userMapper.insert(admin);
            log.info("已创建管理员账号 {}", USERNAME);
        } catch (DuplicateKeyException e) {
            log.warn("没有创建管理员账号：另一个实例刚创建了它，或邮箱 {} 已被占用", admin.getEmail());
        }
    }

    private void updatePassword(Long adminId) {
        User update = new User();
        update.setId(adminId);
        update.setPassword(passwordEncoder.encode(password));
        update.setUpdateTime(LocalDateTime.now());
        userMapper.updateById(update);
        log.info("管理员 {} 的密码已更新为 ADMIN_PASSWORD", USERNAME);
    }
}
