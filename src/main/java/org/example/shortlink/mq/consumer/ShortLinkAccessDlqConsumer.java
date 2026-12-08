package org.example.shortlink.mq.consumer;

import lombok.extern.slf4j.Slf4j;
import org.apache.rocketmq.common.message.MessageExt;
import org.apache.rocketmq.spring.annotation.RocketMQMessageListener;
import org.apache.rocketmq.spring.core.RocketMQListener;
import org.springframework.stereotype.Component;

/**
 * 访问统计死信队列消费者。
 *
 * <p>当消息重试 3 次仍失败后，RocketMQ 会将其投递到死信 Topic：
 * {@code %DLQ%short-link-access-statistics-group}。</p>
 *
 * <p>死信消费者主要做两件事：</p>
 * <ol>
 *   <li>记录日志，便于人工介入排查；</li>
 *   <li>落库到"失败消息表"，供后续补偿或分析。</li>
 * </ol>
 */
@Slf4j
@Component
@RocketMQMessageListener(
        topic = "%DLQ%" + org.example.shortlink.common.constant.MqTopicConstant.ACCESS_STATISTICS_CONSUMER_GROUP,
        consumerGroup = "short-link-access-dlq-consumer-group"
)
public class ShortLinkAccessDlqConsumer implements RocketMQListener<MessageExt> {

    @Override
    public void onMessage(MessageExt message) {
        log.error("收到死信消息，需人工介入 | msgId={} | topic={} | body={}",
                message.getMsgId(), message.getTopic(), new String(message.getBody()));
        // TODO: 落库到 t_mq_dlq_message 表，供运营后台查询
    }
}
