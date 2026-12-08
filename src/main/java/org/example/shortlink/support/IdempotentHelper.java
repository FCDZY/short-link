package org.example.shortlink.support;

import lombok.extern.slf4j.Slf4j;
import org.example.shortlink.common.constant.RedisKeyConstant;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Component;

import java.util.concurrent.TimeUnit;

@Slf4j
@Component
public class IdempotentHelper {

    private final StringRedisTemplate stringRedisTemplate;

    public IdempotentHelper(StringRedisTemplate stringRedisTemplate) {
        this.stringRedisTemplate = stringRedisTemplate;
    }

    public boolean tryConsume(String msgId){
        if(msgId == null || msgId.isEmpty()){
            log.warn("消息ID为空，不做幂等处理,方行处理");
            return true;
        }
        String key = RedisKeyConstant.MSG_IDEMPOTENT_PREFIX + msgId;
        Boolean success = stringRedisTemplate.opsForValue().setIfAbsent(
                key,
                String.valueOf(System.currentTimeMillis()),
                RedisKeyConstant.IDEMPOTENT_TTL_SECONDS,
                TimeUnit.SECONDS);
        boolean firstConsume = Boolean.TRUE.equals(success);
        if (!firstConsume) {
            log.warn("消息ID重复，不做幂等处理,方行处理");
        }
        return firstConsume;
    }

    /**
     * 消费失败时主动清除幂等 Key，允许 MQ 重试时重新处理。
     *
     * <p>注意：只有业务异常导致消费失败才需要调用。如果是统计逻辑本身
     * 对同一消息重复执行无副作用，则可以不调用，直接让 MQ 重试。</p>
     */
    public void releaseOnFailure(String msgId) {
        if (msgId == null || msgId.isEmpty()) {
            return;
        }
        String key = RedisKeyConstant.MSG_IDEMPOTENT_PREFIX + msgId;
        stringRedisTemplate.delete(key);
        log.warn("消费失败，已释放幂等 Key | msgId={}", msgId);
    }
}
