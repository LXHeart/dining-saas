package com.dining.saas.id;

/**
 * ID 生成入口。业务代码只依赖接口，方便将来换实现（号段、美团 Leaf 等）。
 */
public interface IdGenerator {
    long nextId();
}
