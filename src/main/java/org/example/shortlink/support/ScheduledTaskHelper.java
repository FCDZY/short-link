package org.example.shortlink.support;

import jakarta.annotation.Resource;
import lombok.extern.slf4j.Slf4j;
import org.example.shortlink.common.constant.RedisKeyConstant;
import org.example.shortlink.domain.entity.ScheduledTaskLogDO;
import org.example.shortlink.mapper.ScheduledTaskLogMapper;
import org.redisson.api.RLock;
import org.redisson.api.RedissonClient;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Component;

import java.time.LocalDateTime;
import java.util.concurrent.TimeUnit;

/**
 * 定时任务幂等控制助手。
 *
 * <p><b>幂等的两层保障</b>：</p>
 * <ol>
 *   <li><b>Redis 锁</b>：多实例部署时防止同一时刻多个实例同时执行；
 *       单实例场景下也能防止上一次未结束、下一次又被触发。</li>
 *   <li><b>DB 唯一键</b>：{@code (task_name, task_key)} 唯一约束，
 *       防止 Redis 故障或时钟问题导致的重复执行。</li>
 * </ol>
 *
 * <p><b>task_key 的构造</b>：</p>
 * <ul>
 *   <li>按天执行的任务：{@code 20261006}</li>
 *   <li>按小时执行的任务：{@code 2026100612}</li>
 *   <li>每分钟执行的任务：{@code 202610061230}（精确到分钟）</li>
 * </ul>
 *
 * <p>以 task_key 作为幂等维度，让"同一天/同一小时"的任务即使在
 * 应用重启、时钟抖动等情况下，也只执行一次。</p>
 */
@Slf4j
@Component
public class ScheduledTaskHelper {

    @Resource
    private RedissonClient redissonClient;

    @Resource
    private StringRedisTemplate stringRedisTemplate;

    @Resource
    private ScheduledTaskLogMapper taskLogMapper;

    /**
     * 执行带幂等控制的定时任务。
     *
     * @param taskName   任务名，需全局唯一
     * @param taskKey    幂等键（如 "20261006"），同一 key 只会执行一次
     * @param lockTtlSec 锁 TTL（秒），超过该时间自动释放，避免死锁
     * @param action     实际业务逻辑
     */
    public void executeWithIdempotent(String taskName, String taskKey, long lockTtlSec, Runnable action) {
        // ---------- 1. Redis 分布式锁 ----------
        String lockKey = RedisKeyConstant.SCHEDULED_LOCK_PREFIX + taskName + ":" + taskKey;
        RLock lock = redissonClient.getLock(lockKey);
        boolean locked = false;

        try {
            // waitTime = 0：不等待，拿不到锁直接跳过（说明另一实例正在执行）
            locked = lock.tryLock(0, lockTtlSec, TimeUnit.SECONDS);
            if (!locked) {
                log.info("任务已被其他实例执行中，跳过 | task={} | key={}", taskName, taskKey);
                return;
            }

            // ---------- 2. DB 唯一键兜底 ----------
            // 用 SETNX 在 Redis 中再做一次短期占位，防止 DB 插入前的窗口期重复
            String idempotentKey = RedisKeyConstant.SCHEDULED_IDEMPOTENT_PREFIX + taskName + ":" + taskKey;
            Boolean firstTime = stringRedisTemplate.opsForValue().setIfAbsent(
                    idempotentKey, "1", 7, TimeUnit.DAYS);
            if (!Boolean.TRUE.equals(firstTime)) {
                log.info("任务已执行过，跳过 | task={} | key={}", taskName, taskKey);
                return;
            }

            // ---------- 3. 写入任务执行记录（DB 层再兜底一次） ----------
            ScheduledTaskLogDO taskLog = new ScheduledTaskLogDO();
            taskLog.setTaskName(taskName);
            taskLog.setTaskKey(taskKey);
            taskLog.setStatus(0);  // 0-执行中
            taskLog.setStartTime(LocalDateTime.now());
            try {
                taskLogMapper.insert(taskLog);
            } catch (org.springframework.dao.DuplicateKeyException e) {
                // DB 唯一键冲突：说明真的执行过了，清理 Redis 占位避免污染
                stringRedisTemplate.delete(idempotentKey);
                log.info("任务已执行过（DB 唯一键冲突），跳过 | task={} | key={}", taskName, taskKey);
                return;
            }

            // ---------- 4. 执行实际业务 ----------
            long start = System.currentTimeMillis();
            try {
                action.run();
                long cost = System.currentTimeMillis() - start;
                log.info("任务执行成功 | task={} | key={} | cost={}ms", taskName, taskKey, cost);

                // 更新任务记录为成功
                updateTaskLog(taskLog.getId(), 1, null);
            } catch (Exception e) {
                log.error("任务执行失败 | task={} | key={}", taskName, taskKey, e);
                updateTaskLog(taskLog.getId(), 2, truncate(e.getMessage(), 1000));
                // 释放 Redis 占位，允许重试
                stringRedisTemplate.delete(idempotentKey);
                throw e;
            }

        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            log.error("获取任务锁被中断 | task={}", taskName, e);
        } finally {
            if (locked && lock.isHeldByCurrentThread()) {
                lock.unlock();
            }
        }
    }

    /**
     * 更新任务执行记录的状态。
     */
    private void updateTaskLog(Long id, int status, String errorMsg) {
        ScheduledTaskLogDO update = new ScheduledTaskLogDO();
        update.setId(id);
        update.setStatus(status);
        update.setErrorMsg(errorMsg);
        update.setEndTime(LocalDateTime.now());
        taskLogMapper.updateById(update);
    }

    private String truncate(String s, int max) {
        if (s == null) {
            return null;
        }
        return s.length() <= max ? s : s.substring(0, max);
    }
}
