package com.dining.saas.common;

import lombok.Data;

import java.util.Collections;
import java.util.List;

/**
 * 分页结果。page 从 1 开始。
 */
@Data
public class PageResult<T> {

    private long page;
    private long pageSize;
    private long total;
    private List<T> records = Collections.emptyList();

    public static <T> PageResult<T> of(long page, long pageSize, long total, List<T> records) {
        PageResult<T> r = new PageResult<>();
        r.setPage(page);
        r.setPageSize(pageSize);
        r.setTotal(total);
        r.setRecords(records);
        return r;
    }
}
