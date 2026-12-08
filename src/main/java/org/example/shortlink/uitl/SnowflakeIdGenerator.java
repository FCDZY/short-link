package org.example.shortlink.uitl;


import lombok.extern.slf4j.Slf4j;

/**
 * 雪花算法 ID 生成器。
 *
 * <p>ID 结构（共 64 位，最高位为符号位恒 0，保证结果为正数）：</p>
 * <pre>
 *  0 - 0000000000 0000000000 0000000000 0000000000 0 - 00000 - 00000 - 000000000000
 *  │   └──────────────────── 41 位时间戳 ───────────────────┘  └─┬─┘  └─┬─┘  └─────┬─────┘
 *  │                                                          5 位       5 位      12 位
 *  │                                                        数据中心     机器      序列号
 * 符号位
 * </pre>
 *
 * <p>性能：单机每毫秒最多 2^12 = 4096 个 ID，约 409.6 万/秒。</p>
 *
 * <p>线程安全：{@link #nextId()} 使用 {@code synchronized} 修饰，
 * 多线程并发调用不会生成重复 ID。若追求更高并发（通常无必要），
 * 可将 {@code sequence} 改为 {@code AtomicLong} 并做 CAS 重试，
 * 但会引入时钟回拨判断的复杂性。</p>
 *
 * @author short-link
 */
@Slf4j
public class SnowflakeIdGenerator {

    // ==================== 位宽常量 ====================

    /** 序列号占用的位数（每毫秒最多 4096 个） */
    private static final long SEQUENCE_BITS = 12L;

    /** 机器 ID 占用的位数 */
    private static final long WORKER_ID_BITS = 5L;

    /** 数据中心 ID 占用的位数 */
    private static final long DATACENTER_ID_BITS = 5L;

    // ==================== 最大值常量（用于参数校验） ====================

    /** 机器 ID 最大值：31 */
    private static final long MAX_WORKER_ID = ~(-1L << WORKER_ID_BITS);

    /** 数据中心 ID 最大值：31 */
    private static final long MAX_DATACENTER_ID = ~(-1L << DATACENTER_ID_BITS);

    /** 序列号掩码，用于溢出归零：4095 */
    private static final long SEQUENCE_MASK = ~(-1L << SEQUENCE_BITS);

    // ==================== 左移位数 ====================

    /** 机器 ID 需要左移的位数：12 */
    private static final long WORKER_ID_SHIFT = SEQUENCE_BITS;

    /** 数据中心 ID 需要左移的位数：12 + 5 = 17 */
    private static final long DATACENTER_ID_SHIFT = SEQUENCE_BITS + WORKER_ID_BITS;

    /** 时间戳需要左移的位数：12 + 5 + 5 = 22 */
    private static final long TIMESTAMP_SHIFT = SEQUENCE_BITS + WORKER_ID_BITS + DATACENTER_ID_BITS;

    // ==================== 业务常量 ====================

    /**
     * 起始纪元时间戳（毫秒）：2024-01-01 00:00:00 UTC。
     * 使用相对时间戳可以让 41 位时间戳覆盖约 69 年（当前为 2026 年，可用至 2093 年）。
     */
    private static final long EPOCH = 1704067200000L;

    /** 允许的最大时钟回拨毫秒数，超过则抛出异常 */
    private static final long MAX_BACKWARD_MS = 5L;

    // ==================== 实例字段 ====================

    /** 机器 ID（0~31），多机部署时需保证每台机器不同 */
    private final long workerId;

    /** 数据中心 ID（0~31），同一机房内不同机架可区分 */
    private final long datacenterId;

    /** 当前毫秒内的序列号（0~4095），由 synchronized 保护 */
    private long sequence = 0L;

    /** 上一次生成 ID 的时间戳（毫秒），由 synchronized 保护 */
    private long lastTimestamp = -1L;

    // ==================== 静态单例 ====================

    /**
     * 默认单例。生产环境建议通过环境变量或配置中心注入 workerId / datacenterId，
     * 避免多实例部署时 ID 冲突。
     */
    private static volatile SnowflakeIdGenerator INSTANCE;

    /**
     * 获取默认单例。
     *
     * <p>workerId / datacenterId 从 JVM 系统属性 {@code snowflake.workerId}
     * 与 {@code snowflake.datacenterId} 读取，默认均为 1。</p>
     */
    public static SnowflakeIdGenerator getInstance() {
        if (INSTANCE == null) {
            synchronized (SnowflakeIdGenerator.class) {
                if (INSTANCE == null) {
                    long workerId = Long.getLong("snowflake.workerId", 1L);
                    long datacenterId = Long.getLong("snowflake.datacenterId", 1L);
                    INSTANCE = new SnowflakeIdGenerator(workerId, datacenterId);
                }
            }
        }
        return INSTANCE;
    }

    // ==================== 构造方法 ====================

    /**
     * 构造雪花算法生成器。
     *
     * @param workerId     机器 ID，范围 [0, 31]
     * @param datacenterId 数据中心 ID，范围 [0, 31]
     * @throws IllegalArgumentException 参数越界时抛出
     */
    public SnowflakeIdGenerator(long workerId, long datacenterId) {
        if (workerId < 0 || workerId > MAX_WORKER_ID) {
            throw new IllegalArgumentException(
                    String.format("workerId 必须在 [0, %d] 之间，当前值：%d", MAX_WORKER_ID, workerId));
        }
        if (datacenterId < 0 || datacenterId > MAX_DATACENTER_ID) {
            throw new IllegalArgumentException(
                    String.format("datacenterId 必须在 [0, %d] 之间，当前值：%d", MAX_DATACENTER_ID, datacenterId));
        }
        this.workerId = workerId;
        this.datacenterId = datacenterId;
    }

    // ==================== 核心方法 ====================

    /**
     * 生成下一个全局唯一 ID。
     *
     * <p>算法流程：</p>
     * <ol>
     *   <li>获取当前毫秒时间戳</li>
     *   <li>若时间戳 < 上次时间戳（时钟回拨），进入回拨处理逻辑</li>
     *   <li>若时间戳 == 上次时间戳，序列号 +1；若序列号溢出则等待下一毫秒</li>
     *   <li>若时间戳 > 上次时间戳，序列号重置为 0</li>
     *   <li>按位或拼装最终 ID</li>
     * </ol>
     *
     * @return 全局唯一的 long 型 ID（正数）
     * @throws IllegalStateException 时钟大幅回拨导致无法生成 ID 时抛出
     */
    public synchronized long nextId() {
        long timestamp = currentTimeMillis();

        // ---------- 时钟回拨处理 ----------
        if (timestamp < lastTimestamp) {
            long offset = lastTimestamp - timestamp;
            if (offset <= MAX_BACKWARD_MS) {
                // 小幅回拨：自旋等待追平（等待期间持有锁，其他线程会阻塞，但时间很短）
                log.warn("检测到时钟小幅回拨 {} ms，自旋等待追平", offset);
                while (timestamp < lastTimestamp) {
                    timestamp = currentTimeMillis();
                }
            } else {
                // 大幅回拨：直接拒绝，避免生成重复 ID
                throw new IllegalStateException(
                        String.format("时钟回拨过大：%d ms，拒绝生成 ID。请检查 NTP 服务", offset));
            }
        }

        // ---------- 同毫秒内序列号自增 ----------
        if (timestamp == lastTimestamp) {
            sequence = (sequence + 1) & SEQUENCE_MASK;
            if (sequence == 0) {
                // 当前毫秒的 4096 个序列号已耗尽，等待下一毫秒
                timestamp = tilNextMillis(lastTimestamp);
            }
        } else {
            // 新的毫秒，序列号归零
            sequence = 0L;
        }

        lastTimestamp = timestamp;

        // ---------- 拼装 ID ----------
        return ((timestamp - EPOCH) << TIMESTAMP_SHIFT)
                | (datacenterId << DATACENTER_ID_SHIFT)
                | (workerId << WORKER_ID_SHIFT)
                | sequence;
    }



    /**
     * 阻塞自旋直到下一毫秒到来。
     *
     * @param lastTimestamp 上一次生成 ID 的时间戳
     * @return 大于 lastTimestamp 的新时间戳
     */
    private long tilNextMillis(long lastTimestamp) {
        long timestamp = currentTimeMillis();
        while (timestamp <= lastTimestamp) {
            timestamp = currentTimeMillis();
        }
        return timestamp;
    }

    /**
     * 获取当前时间戳（毫秒），便于单元测试时替换。
     */
    protected long currentTimeMillis() {
        return System.currentTimeMillis();
    }

    // ==================== 解析方法（调试用） ====================

    /**
     * 从 ID 中解析出生成时间（毫秒时间戳）。
     *
     * @param id 雪花 ID
     * @return 生成时刻的 UNIX 毫秒时间戳
     */
    public static long parseTimestamp(long id) {
        return (id >> TIMESTAMP_SHIFT) + EPOCH;
    }

    /**
     * 从 ID 中解析出数据中心 ID。
     */
    public static long parseDatacenterId(long id) {
        return (id >> DATACENTER_ID_SHIFT) & MAX_DATACENTER_ID;
    }

    /**
     * 从 ID 中解析出机器 ID。
     */
    public static long parseWorkerId(long id) {
        return (id >> WORKER_ID_SHIFT) & MAX_WORKER_ID;
    }

    /**
     * 从 ID 中解析出序列号。
     */
    public static long parseSequence(long id) {
        return id & SEQUENCE_MASK;
    }
}