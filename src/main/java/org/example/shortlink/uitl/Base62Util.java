package org.example.shortlink.uitl;

/**
 * 62 进制转换工具类。
 *
 * <p>字符集：{@code 0123456789abcdefghijklmnopqrstuvwxyzABCDEFGHIJKLMNOPQRSTUVWXYZ}</p>
 *
 * <p>转换关系：</p>
 * <ul>
 *   <li>0  → "0"</li>
 *   <li>61 → "Z"</li>
 *   <li>62 → "10"</li>
 * </ul>
 *
 * <p>长度分析：雪花算法生成的 ID 最大值为 {@link Long#MAX_VALUE} = 9.22e18，
 * 而 62^11 ≈ 5.20e19，因此编码结果最长 11 位，短链接场景下足够短。</p>
 *
 * <p>线程安全：所有方法均为静态无状态方法，并发调用无竞争。</p>
 *
 * <p><b>注意</b>：本类的字符集是<b>顺序排列</b>的，同一 ID 编码结果固定且可枚举。
 * 若担心短码被猜测遍历，可改用「打乱字符集 + 保持解密映射一致」的变体
 * （见文末扩展建议）。</p>
 *
 * @author short-link
 */
public final class Base62Util {

    // ==================== 常量 ====================

    /** 62 进制字符集，顺序固定。修改此常量会导致历史短码全部失效 */
    private static final String ALPHABET =
            "0123456789abcdefghijklmnopqrstuvwxyzABCDEFGHIJKLMNOPQRSTUVWXYZ";

    /** 进制基数 */
    private static final int BASE = 62;

    /** 字符集数组形式，编码时 O(1) 取字符 */
    private static final char[] ALPHABET_CHARS = ALPHABET.toCharArray();

    /**
     * 反向查找表：ASCII 码 → 该字符对应的数值。
     * <p>大小 128 足以覆盖全部可见 ASCII 字符。非法字符位置保持 -1。</p>
     */
    private static final int[] LOOKUP_TABLE = new int[128];

    static {
        // 初始化为 -1，表示非法字符
        java.util.Arrays.fill(LOOKUP_TABLE, -1);
        for (int i = 0; i < ALPHABET_CHARS.length; i++) {
            LOOKUP_TABLE[ALPHABET_CHARS[i]] = i;
        }
    }

    /** 工具类禁止实例化 */
    private Base62Util() {
        throw new UnsupportedOperationException("工具类不允许实例化");
    }

    // ==================== 编码 ====================

    /**
     * 将非负 long 型 ID 编码为 62 进制短码。
     *
     * <p>算法：不断对 62 取余得到最低位字符，再整除 62，直到被除数为 0。
     * 由于是从低位到高位生成，需要从数组尾部向前填充。</p>
     *
     * @param id 待编码的 ID，必须 {@code >= 0}
     * @return 62 进制字符串（不含前导零）
     * @throws IllegalArgumentException id 为负数时抛出
     */
    public static String encode(long id) {
        if (id < 0) {
            throw new IllegalArgumentException("id 必须为非负数，当前值：" + id);
        }
        // 边界：0 直接返回字符集中的第一个字符
        if (id == 0) {
            return String.valueOf(ALPHABET_CHARS[0]);
        }

        // long 最大 9.22e18，62 进制最长 11 位，预留 11 位缓冲
        char[] buf = new char[11];
        int pos = buf.length;

        // 从低位到高位逐位填充，pos 向前移动
        while (id > 0) {
            int remainder = (int) (id % BASE);         // 余数范围 [0, 61]
            buf[--pos] = ALPHABET_CHARS[remainder];
            id /= BASE;
        }

        // buf 中 [pos, buf.length) 区间即为有效字符
        return new String(buf, pos, buf.length - pos);
    }

    // ==================== 解码 ====================

    /**
     * 将 62 进制短码还原为原始 long 型 ID。
     *
     * <p>算法：从左到右遍历每个字符，{@code result = result * 62 + charValue}。
     * 每步都做溢出检查，防止恶意输入导致数值溢出。</p>
     *
     * @param shortCode 62 进制字符串，非空
     * @return 原始 long 型 ID
     * @throws IllegalArgumentException 入参为 null、空串、含非法字符或数值溢出时抛出
     */
    public static long decode(String shortCode) {
        if (shortCode == null || shortCode.isEmpty()) {
            throw new IllegalArgumentException("shortCode 不能为空");
        }

        long result = 0L;
        int len = shortCode.length();

        for (int i = 0; i < len; i++) {
            char c = shortCode.charAt(i);

            // ASCII 越界检查（防止负数索引）
            if (c >= LOOKUP_TABLE.length) {
                throw new IllegalArgumentException("非法字符：" + c);
            }

            int value = LOOKUP_TABLE[c];
            if (value < 0) {
                throw new IllegalArgumentException("非法字符：" + c);
            }

            // 溢出检查：result * 62 + value 是否超过 Long.MAX_VALUE
            // 等价于：result > (Long.MAX_VALUE - value) / BASE
            if (result > (Long.MAX_VALUE - value) / BASE) {
                throw new IllegalArgumentException("短码超出 long 范围，无法解码：" + shortCode);
            }

            result = result * BASE + value;
        }

        return result;
    }

    // ==================== 辅助方法 ====================

    /**
     * 判断字符串是否为合法的 62 进制短码。
     *
     * <p>仅做字符合法性校验，不做溢出校验。适合在参数入口做快速过滤。</p>
     *
     * @param shortCode 待校验字符串
     * @return true 表示全部字符均在字符集内
     */
    public static boolean isValid(String shortCode) {
        if (shortCode == null || shortCode.isEmpty()) {
            return false;
        }
        for (int i = 0; i < shortCode.length(); i++) {
            char c = shortCode.charAt(i);
            if (c >= LOOKUP_TABLE.length || LOOKUP_TABLE[c] < 0) {
                return false;
            }
        }
        return true;
    }

    /**
     * 编码为固定长度的短码，不足位补字符集第一位（即 '0'）。
     *
     * <p>固定长度便于数据库存储与索引，且短码看起来更整齐。
     * 雪花 ID 编码后长度通常为 11 位，建议 {@code fixedLength = 11}。</p>
     *
     * @param id          待编码 ID
     * @param fixedLength 期望长度
     * @return 定长短码
     * @throws IllegalArgumentException 编码结果超过 fixedLength 时抛出
     */
    public static String encodeFixed(long id, int fixedLength) {
        String raw = encode(id);
        if (raw.length() > fixedLength) {
            throw new IllegalArgumentException(
                    String.format("编码长度 %d 超过期望长度 %d", raw.length(), fixedLength));
        }
        // 前置补 '0'
        StringBuilder sb = new StringBuilder(fixedLength);
        for (int i = raw.length(); i < fixedLength; i++) {
            sb.append(ALPHABET_CHARS[0]);
        }
        sb.append(raw);
        return sb.toString();
    }

    /**
     * 获取当前使用的字符集（只读用途，如前端展示）。
     */
    public static String getAlphabet() {
        return ALPHABET;
    }
}