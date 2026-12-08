package org.example.shortlink.common.constant;

/**
 * Redis Key 命名规范集中管理。
 *
 * <p>命名约定：{@code 业务模块:数据类型:业务主键}，便于 SCAN 与运维排查。</p>
 */
public final class RedisKeyConstant {

    private RedisKeyConstant() {}

    // ==================== 短链接相关 Key ====================

    /** 短码 → 原始 URL 映射缓存，例如 short-link:map:aB3xK9 */
    public static final String SHORT_LINK_MAP_PREFIX = "short-link:map:";

    /** 创建短链时的分布式锁，按 URL MD5 加锁 */
    public static final String CREATE_LOCK_PREFIX = "short-link:lock:create:";

    /** 创建短链的滑动窗口限流 Key（按客户端 IP） */
    public static final String RATE_LIMIT_CREATE_PREFIX = "short-link:ratelimit:create:";

    /** 布隆过滤器名称（Redisson 内部以此作为 Redis Key） */
    public static final String BLOOM_FILTER_NAME = "short-link:bloom";

    /** 访问短链时的分布式锁（防缓存击穿），按短码加锁 */
    public static final String ACCESS_LOCK_PREFIX = "short-link:lock:access:";

    // ==================== 缓存特殊标记 ====================

    /**
     * 空值标记：表示短码在 DB 中确实不存在（或已被禁用）。
     * <p>用于防止缓存穿透：布隆过滤器的假阳性会让极少部分无效短码通过前置判断，
     * 查 DB 无果后写入此标记，短时间内不再重复查 DB。</p>
     */
    public static final String CACHE_NULL_MARKER = "__NULL__";

    /**
     * 过期标记：表示短码在 DB 中存在但已过期。
     * <p>与空值标记分开是为了让跳转接口返回精确的业务错误（"链接已失效" vs "链接不存在"）。</p>
     */
    public static final String CACHE_EXPIRED_MARKER = "__EXPIRED__";



    // ==================== 缓存 TTL 相关 ====================

    /**
     * 随机偏移上限（秒）。
     * <p>用于在基础 TTL 上叠加 [0, 300) 秒的随机值，避免同一批 Key 集中失效造成缓存雪崩。</p>
     */
    public static final int CACHE_TTL_RANDOM_BOUND_SECONDS = 300;

    /**
     * 幂等 Key TTL（秒）：保留 3 天。
     * <p>RocketMQ 消息重试最多 16 次，默认间隔最长约 2 小时，
     * 3 天足够覆盖所有可能的重投递场景。</p>
     */
    public static final long IDEMPOTENT_TTL_SECONDS = 3 * 24 * 3600L;

    /**
     * 统计 Key TTL（秒）：保留 90 天。
     * <p>PV/UV 数据长期保留，便于做同比分析；过期后可归档到数据仓库。</p>
     */
    public static final long STATISTICS_TTL_SECONDS = 90 * 24 * 3600L;

    // ==================== UV Bitmap 参数 ====================

    /**
     * UV Bitmap 位长度：2^24 = 16,777,216 位（约 2 MB）。
     * <p>使用 IP 的 32 位整数对 2^24 取模作为偏移。</p>
     * <p><b>权衡</b>：位长度越大精度越高、内存越大。2^24 在百万级日活下
     * 的碰撞概率可以忽略，内存占用仅 2MB/天/短链。</p>
     */
    public static final long UV_BITMAP_SIZE = 1L << 24;

    /**
     * 日期格式：yyyyMMdd，用于按天分片统计 Key。
     */
    public static final String DATE_PATTERN = "yyyyMMdd";

    // ==================== 统计相关 Key ====================

    /**
     * 消息幂等 Key 前缀。
     * <p>格式：{@code short-link:msg:idempotent:{msgId}}</p>
     * <p>消费成功时写入并设置 TTL，未过期的 Key 表示消息已消费过。</p>
     */
    public static final String MSG_IDEMPOTENT_PREFIX = "short-link:msg:idempotent:";

    /**
     * PV 计数 Key 前缀。
     * <p>格式：{@code short-link:pv:{shortCode}:{yyyyMMdd}}</p>
     */
    public static final String PV_PREFIX = "short-link:pv:";

    /**
     * UV Bitmap Key 前缀。
     * <p>格式：{@code short-link:uv:{shortCode}:{yyyyMMdd}}</p>
     */
    public static final String UV_PREFIX = "short-link:uv:";

    /**
     * 全局日汇总 UV Bitmap（所有短链合并统计）。
     */
    public static final String UV_GLOBAL_PREFIX = "short-link:uv:global:";

    // ==================== 定时任务相关 Key ====================

    /** 定时任务分布式锁前缀 */
    public static final String SCHEDULED_LOCK_PREFIX = "short-link:scheduled:lock:";

    /** 定时任务幂等键前缀 */
    public static final String SCHEDULED_IDEMPOTENT_PREFIX = "short-link:scheduled:idempotent:";

    /** 需要同步统计数据的短码集合（Redis Set），定时任务扫描该集合 */
    public static final String PENDING_STAT_CODES = "short-link:stats:pending-codes";

}