package com.javaee.aiservice.support;

import com.javaee.common.config.RedisConfig;
import org.springframework.data.redis.connection.RedisConnectionFactory;
import org.springframework.data.redis.core.HashOperations;
import org.springframework.data.redis.core.ListOperations;
import org.springframework.data.redis.core.RedisTemplate;
import org.springframework.data.redis.core.ValueOperations;
import org.springframework.data.redis.core.ZSetOperations;
import org.springframework.data.redis.serializer.RedisSerializer;

import java.time.Duration;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.TimeUnit;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyCollection;
import static org.mockito.ArgumentMatchers.anyDouble;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyMap;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * 内存版 RedisTemplate 替身，只覆盖业务代码用到的 String / Hash / List / ZSet 操作，不模拟过期。
 * 写入的值经过生产用的 RedisConfig 序列化器再读回来，所以读到的类型和真 Redis 一样：
 * Map、List 和基础类型，不是写入时的那个类。直接 mock 返回原对象测不出这一点。
 */
public final class JsonRedisFake {

    private final Map<String, Object> store = new HashMap<>();
    private final RedisSerializer<Object> serializer;
    private final RedisTemplate<String, Object> template;

    @SuppressWarnings("unchecked")
    public JsonRedisFake() {
        RedisTemplate<String, Object> configured = new RedisConfig().redisTemplate(mock(RedisConnectionFactory.class));
        serializer = (RedisSerializer<Object>) configured.getValueSerializer();
        template = mock(RedisTemplate.class);
        stubKeys();
        stubValues();
        stubHashes();
        stubLists();
        stubSortedSets();
    }

    public RedisTemplate<String, Object> template() {
        return template;
    }

    private Object stored(Object value) {
        return serializer.deserialize(serializer.serialize(value));
    }

    private void stubKeys() {
        when(template.delete(anyString())).thenAnswer(invocation -> store.remove(invocation.<String>getArgument(0)) != null);
        when(template.delete(anyCollection())).thenAnswer(invocation -> {
            Collection<String> keys = invocation.getArgument(0);
            return keys.stream().filter(key -> store.remove(key) != null).count();
        });
        when(template.hasKey(anyString())).thenAnswer(invocation -> store.containsKey(invocation.<String>getArgument(0)));
        when(template.expire(anyString(), any(Duration.class)))
                .thenAnswer(invocation -> store.containsKey(invocation.<String>getArgument(0)));
    }

    @SuppressWarnings("unchecked")
    private void stubValues() {
        ValueOperations<String, Object> values = mock(ValueOperations.class);
        when(template.opsForValue()).thenReturn(values);
        doAnswer(invocation -> store.put(invocation.getArgument(0), stored(invocation.getArgument(1))))
                .when(values).set(anyString(), any());
        doAnswer(invocation -> store.put(invocation.getArgument(0), stored(invocation.getArgument(1))))
                .when(values).set(anyString(), any(), any(Duration.class));
        doAnswer(invocation -> store.put(invocation.getArgument(0), stored(invocation.getArgument(1))))
                .when(values).set(anyString(), any(), anyLong(), any(TimeUnit.class));
        when(values.setIfAbsent(anyString(), any(), any(Duration.class))).thenAnswer(invocation ->
                store.putIfAbsent(invocation.getArgument(0), stored(invocation.getArgument(1))) == null);
        when(values.get(any())).thenAnswer(invocation -> store.get(invocation.<String>getArgument(0)));
        when(values.getAndDelete(anyString())).thenAnswer(invocation -> store.remove(invocation.<String>getArgument(0)));
    }

    @SuppressWarnings({"unchecked", "rawtypes"})
    private void stubHashes() {
        HashOperations<String, Object, Object> hashes = mock(HashOperations.class);
        when(template.opsForHash()).thenReturn((HashOperations) hashes);
        doAnswer(invocation -> hash(invocation.getArgument(0)).put(invocation.getArgument(1), stored(invocation.getArgument(2))))
                .when(hashes).put(anyString(), any(), any());
        doAnswer(invocation -> {
            Map<Object, Object> fields = invocation.getArgument(1);
            fields.forEach((field, value) -> hash(invocation.getArgument(0)).put(field, stored(value)));
            return null;
        }).when(hashes).putAll(anyString(), anyMap());
        when(hashes.get(anyString(), any())).thenAnswer(invocation -> {
            Map<Object, Object> hash = (Map<Object, Object>) store.get(invocation.<String>getArgument(0));
            return hash == null ? null : hash.get(invocation.getArgument(1));
        });
        when(hashes.entries(anyString())).thenAnswer(invocation -> {
            Map<Object, Object> hash = (Map<Object, Object>) store.get(invocation.<String>getArgument(0));
            return hash == null ? Map.of() : new LinkedHashMap<>(hash);
        });
    }

    @SuppressWarnings("unchecked")
    private void stubLists() {
        ListOperations<String, Object> lists = mock(ListOperations.class);
        when(template.opsForList()).thenReturn(lists);
        when(lists.rightPushAll(anyString(), anyCollection())).thenAnswer(invocation -> {
            List<Object> list = list(invocation.getArgument(0));
            Collection<Object> values = invocation.getArgument(1);
            values.forEach(value -> list.add(stored(value)));
            return (long) list.size();
        });
        doAnswer(invocation -> {
            List<Object> list = list(invocation.getArgument(0));
            List<Object> kept = new ArrayList<>(slice(list, invocation.getArgument(1), invocation.getArgument(2)));
            list.clear();
            list.addAll(kept);
            return null;
        }).when(lists).trim(anyString(), anyLong(), anyLong());
        when(lists.range(anyString(), anyLong(), anyLong())).thenAnswer(invocation -> {
            List<Object> list = (List<Object>) store.get(invocation.<String>getArgument(0));
            return list == null ? List.of() : new ArrayList<>(slice(list, invocation.getArgument(1), invocation.getArgument(2)));
        });
    }

    @SuppressWarnings("unchecked")
    private void stubSortedSets() {
        ZSetOperations<String, Object> zsets = mock(ZSetOperations.class);
        when(template.opsForZSet()).thenReturn(zsets);
        when(zsets.add(anyString(), any(), anyDouble())).thenAnswer(invocation ->
                zset(invocation.getArgument(0)).put(stored(invocation.getArgument(1)), invocation.getArgument(2)) == null);
        when(zsets.reverseRange(anyString(), anyLong(), anyLong())).thenAnswer(invocation -> {
            Map<Object, Double> zset = (Map<Object, Double>) store.get(invocation.<String>getArgument(0));
            if (zset == null) {
                return Set.of();
            }
            List<Object> byScore = zset.entrySet().stream()
                    .sorted(Map.Entry.<Object, Double>comparingByValue(Comparator.reverseOrder()))
                    .map(Map.Entry::getKey)
                    .toList();
            return new LinkedHashSet<>(slice(byScore, invocation.getArgument(1), invocation.getArgument(2)));
        });
        when(zsets.remove(anyString(), any(Object[].class))).thenAnswer(invocation -> {
            Object[] arguments = invocation.getArguments();
            Map<Object, Double> zset = (Map<Object, Double>) store.get((String) arguments[0]);
            if (zset == null) {
                return 0L;
            }
            return Arrays.stream(arguments, 1, arguments.length).filter(member -> zset.remove(member) != null).count();
        });
    }

    @SuppressWarnings("unchecked")
    private Map<Object, Object> hash(String key) {
        return (Map<Object, Object>) store.computeIfAbsent(key, ignored -> new LinkedHashMap<>());
    }

    @SuppressWarnings("unchecked")
    private List<Object> list(String key) {
        return (List<Object>) store.computeIfAbsent(key, ignored -> new ArrayList<>());
    }

    @SuppressWarnings("unchecked")
    private Map<Object, Double> zset(String key) {
        return (Map<Object, Double>) store.computeIfAbsent(key, ignored -> new HashMap<>());
    }

    /** Redis 的下标语义：闭区间，负数从尾部数。 */
    private static <T> List<T> slice(List<T> items, long start, long end) {
        int size = items.size();
        int from = (int) Math.max(start < 0 ? size + start : start, 0);
        int to = (int) Math.min(end < 0 ? size + end : end, size - 1);
        return from > to ? List.of() : items.subList(from, to + 1);
    }
}
