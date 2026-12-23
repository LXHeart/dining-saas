package com.dining.saas;

import com.dining.saas.common.BizException;
import com.dining.saas.id.SnowflakeIdGenerator;
import org.junit.jupiter.api.Test;

import java.util.HashSet;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.*;

class SnowflakeIdGeneratorTest {

    @Test
    void 生成的ID必须唯一且不重复() {
        SnowflakeIdGenerator gen = new SnowflakeIdGenerator(1, 1);
        Set<Long> ids = new HashSet<>();
        int n = 20000;
        for (int i = 0; i < n; i++) {
            assertTrue(ids.add(gen.nextId()), "第 " + i + " 个 ID 重复了");
        }
        assertEquals(n, ids.size());
    }

    @Test
    void workerId超出范围应当构造失败() {
        assertThrows(IllegalArgumentException.class, () -> new SnowflakeIdGenerator(32, 0));
    }

    @Test
    void 时钟回拨必须抛异常而不是生成重复ID() {
        // 构造一个 "上次时间戳在未来" 的状态来模拟回拨
        SnowflakeIdGenerator gen = new SnowflakeIdGenerator(0, 0);
        long first = gen.nextId();
        assertTrue(first > 0);

        // 通过反射把 lastTimestamp 推到未来 100ms，触发回拨分支
        try {
            var field = SnowflakeIdGenerator.class.getDeclaredField("lastTimestamp");
            field.setAccessible(true);
            field.set(gen, System.currentTimeMillis() + 100);
        } catch (ReflectiveOperationException e) {
            fail("测试前置条件失败: " + e.getMessage());
        }

        // 回拨超过 5ms 阈值，必须拒绝生成，绝不能产出可能重复的 ID
        assertThrows(BizException.class, gen::nextId);
    }
}
