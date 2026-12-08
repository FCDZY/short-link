package org.example.shortlink.common.constant;

/**
 * RocketMQ Topic / Tag 常量。
 */
public final class MqTopicConstant {

    private MqTopicConstant() {}

    /** 短链接业务主 Topic */
    public static final String SHORT_LINK_TOPIC = "short-link-topic";

    /** 访问事件 Tag：短链接被访问时投递 */
    public static final String TAG_ACCESS = "ACCESS";

    /** 创建事件 Tag：短链接被创建时投递（可选，预留给后续使用） */
    public static final String TAG_CREATE = "CREATE";

    /** 过期事件 Tag：短链接过期时投递（可选） */
    public static final String TAG_EXPIRE = "EXPIRE";

    /** RocketMQ 发送目标格式：topic:tag */
    public static final String DEST_ACCESS = SHORT_LINK_TOPIC + ":" + TAG_ACCESS;

    /** 访问统计消费者组 */
    public static final String ACCESS_STATISTICS_CONSUMER_GROUP = "short-link-access-statistics-group";
}
