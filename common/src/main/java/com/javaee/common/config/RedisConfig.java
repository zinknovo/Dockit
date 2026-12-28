package com.javaee.common.config;

import org.springframework.cache.annotation.EnableCaching;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.data.redis.connection.RedisConnectionFactory;
import org.springframework.data.redis.core.RedisTemplate;
import org.springframework.data.redis.serializer.Jackson2JsonRedisSerializer;
import org.springframework.data.redis.serializer.StringRedisSerializer;

/**
 * @author qxk
 * @description: Redis序列化配置（解决乱码、解决java数据存不进redis的问题）
 */
@Configuration
@EnableCaching
public class RedisConfig {

    /**
     * key 存字符串，value 存不带类型信息的 JSON。
     * 读回来的是 Map、List 和基础类型，不是写入时的那个类，读取方要按目标类型
     * ObjectMapper.convertValue 一次。不开 default typing：类名不进存储格式，
     * 也不给多态反序列化留口子。没有 getter 的类要显式标出字段可见性才写得进去。
     * @param connectionFactory Redis连接工厂
     * @return RedisTemplate实例
     */
    @Bean
    public RedisTemplate<String, Object> redisTemplate(RedisConnectionFactory connectionFactory) {
        RedisTemplate<String, Object> template = new RedisTemplate<>();
        template.setConnectionFactory(connectionFactory);

        Jackson2JsonRedisSerializer<Object> jackson2JsonRedisSerializer = new Jackson2JsonRedisSerializer<>(Object.class);

        StringRedisSerializer stringRedisSerializer = new StringRedisSerializer();

        // key一般用string序列化，value用jackson2JsonRedisSerializer序列化
        template.setKeySerializer(stringRedisSerializer);
        template.setHashKeySerializer(stringRedisSerializer);
        template.setValueSerializer(jackson2JsonRedisSerializer);
        template.setHashValueSerializer(jackson2JsonRedisSerializer);

        template.afterPropertiesSet();
        return template;
    }
}
