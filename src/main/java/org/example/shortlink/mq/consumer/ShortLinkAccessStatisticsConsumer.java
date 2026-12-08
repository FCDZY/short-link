package org.example.shortlink.mq.consumer;

import jakarta.annotation.Resource;
import lombok.extern.slf4j.Slf4j;
import org.apache.rocketmq.spring.annotation.RocketMQMessageListener;
import org.apache.rocketmq.spring.core.RocketMQListener;
import org.example.shortlink.common.constant.MqTopicConstant;
import org.example.shortlink.domain.message.ShortLinkAccessMessage;
import org.example.shortlink.support.IdempotentHelper;
import org.example.shortlink.support.StatisticsService;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;

@Slf4j
@Component
@RocketMQMessageListener(
        topic = MqTopicConstant.SHORT_LINK_TOPIC,
        selectorExpression = MqTopicConstant.TAG_ACCESS,
        consumerGroup = MqTopicConstant.ACCESS_STATISTICS_CONSUMER_GROUP,
        consumeMode = org.apache.rocketmq.spring.annotation.ConsumeMode.CONCURRENTLY,
        messageModel = org.apache.rocketmq.spring.annotation.MessageModel.CLUSTERING,
        maxReconsumeTimes = 3,
        consumeThreadMax = 32
)
public class ShortLinkAccessStatisticsConsumer implements RocketMQListener<ShortLinkAccessMessage> {

    @Autowired
    private IdempotentHelper idempotentHelper;

    @Resource
    private StatisticsService statisticsService;


    @Override
    public void onMessage(ShortLinkAccessMessage message) {
        if (message == null || message.getMsgId() == null || message.getShortCode() == null) {
            log.warn("收到非法访问消息，丢弃 | message={}", message);
            // 不抛异常，避免无法反序列化的消息反复重试
            return;
        }

        String msgId = message.getMsgId();
        if (!idempotentHelper.tryConsume(msgId)) {
            log.warn("重复消费，丢弃 | message={}", message);
            return;
        }

        // ---------- 2. 执行统计 ----------
        try {
            statisticsService.recordAccess(message);
            log.info("访问统计完成 | msgId={} | shortCode={} | ip={}",
                    msgId, message.getShortCode(), message.getClientIp());
        } catch (Exception e) {
            // ---------- 3. 统计失败：释放幂等 Key，抛异常让 MQ 重试 ----------
            log.error("访问统计失败，将触发 MQ 重试 | msgId={} | shortCode={}",
                    msgId, message.getShortCode(), e);
            idempotentHelper.releaseOnFailure(msgId);
            // 抛出异常，RocketMQ 会按重试策略重投递
            throw e;
        }
    }
}
