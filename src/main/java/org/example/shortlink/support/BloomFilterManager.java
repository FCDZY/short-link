package org.example.shortlink.support;

import jakarta.annotation.PostConstruct;
import jakarta.annotation.Resource;
import lombok.extern.slf4j.Slf4j;
import org.example.shortlink.common.constant.RedisKeyConstant;
import org.redisson.api.RBloomFilter;
import org.redisson.api.RedissonClient;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

/**
 * 布隆过滤器管理器。
 *
 * <p>用途：在访问短链时做前置判空，避免大量无效短码穿透到 DB。</p>
 *
 * <p>特性说明：</p>
 * <ul>
 *   <li>存在假阳性（false positive），不存在假阴性（false negative）；</li>
 *   <li>不支持删除；短码被软删除后，布隆过滤器仍会返回 contains=true，需要后续访问逻辑二次校验；</li>
 *   <li>数据存储在 Redis，多实例共享。</li>
 * </ul>
 */
@Slf4j
@Component
public class BloomFilterManager {

    @Resource
    private RedissonClient redissonClient;

    /** 预估元素数量 */
    @Value("${short-link.cache.bloom.expected-insertions:1000000}")
    private long expectedInsertions;

    /** 允许的误判率 */
    @Value("${short-link.cache.bloom.false-probability:0.01}")
    private double falseProbability;

    private RBloomFilter<String> bloomFilter;

    /**
     * 初始化布隆过滤器。
     * <p>{@code tryInit} 仅在 Redis 中不存在该过滤器时生效，重复调用不会重置数据。</p>
     */
    @PostConstruct
    public void init() {
        this.bloomFilter = redissonClient.getBloomFilter(RedisKeyConstant.BLOOM_FILTER_NAME);
        this.bloomFilter.tryInit(expectedInsertions, falseProbability);
        log.info("布隆过滤器初始化完成 | name={} | expectedInsertions={} | falseProbability={}",
                RedisKeyConstant.BLOOM_FILTER_NAME, expectedInsertions, falseProbability);
    }

    /**
     * 判断短码是否<b>可能</b>存在。
     *
     * @return false 表示一定不存在；true 表示可能存在（需后续校验）
     */
    public boolean mightContain(String shortCode) {
        return bloomFilter.contains(shortCode);
    }

    /** 将短码加入布隆过滤器 */
    public void add(String shortCode) {
        bloomFilter.add(shortCode);
    }
}