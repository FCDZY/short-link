package org.example.shortlink.mq;

import jakarta.annotation.Resource;
import lombok.extern.slf4j.Slf4j;
import org.apache.rocketmq.client.producer.SendCallback;
import org.apache.rocketmq.client.producer.SendResult;
import org.apache.rocketmq.spring.core.RocketMQTemplate;
import org.example.shortlink.common.constant.MqTopicConstant;
import org.example.shortlink.domain.message.ShortLinkAccessMessage;
import org.springframework.stereotype.Component;

import java.util.UUID;

/**
 * 短链接访问事件生产者。
 *
 * <p>设计原则：</p>
 * <ul>
 *   <li><b>异步投递</b>：不阻塞跳转主链路，避免 MQ 抖动导致 302 响应变慢；</li>
 *   <li><b>吞掉异常</b>：MQ 投递失败不影响跳转结果，只记录日志。访问统计丢一两条比用户跳转失败严重性低得多；</li>
 *   <li><b>不重试</b>：访问事件属于可丢失数据，不用为它引入本地消息表。</li>
 * </ul>
 */
@Slf4j
@Component
public class ShortLinkAccessProducer {

    @Resource
    private RocketMQTemplate rocketMQTemplate;

    /**
     * 异步投递访问事件。
     *
     * @param message 消息体
     */
    public void sendAccessAsync(ShortLinkAccessMessage message) {
        // 生产端生成业务消息ID；如果调用方已设置则不覆盖
        if (message.getMsgId() == null) {
            message.setMsgId(UUID.randomUUID().toString().replace("-", ""));
        }

        try {
            rocketMQTemplate.asyncSend(
                    MqTopicConstant.DEST_ACCESS,
                    message,
                    new SendCallback() {
                        @Override
                        public void onSuccess(SendResult sendResult) {
                            log.info("访问消息投递成功 | shortCode={} | msgId={}",
                                    message.getShortCode(), sendResult.getMsgId());
                        }

                        @Override
                        public void onException(Throwable e) {
                            log.error("访问消息投递失败 | shortCode={}",
                                    message.getShortCode(), e);
                        }
                    }
            );
        } catch (Exception e) {
            // 兜底：asyncSend 本身抛异常（如序列化失败、nameServer 不可达）
            log.error("访问消息发送异常 | shortCode={}", message.getShortCode(), e);
        }
    }
}