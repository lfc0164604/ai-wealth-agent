package com.bank.wealth.mcp.search;

import java.util.List;

/** 文本向量化接口：输入若干文本，按相同顺序返回各自向量。 */
@FunctionalInterface
public interface Embedder {
    /** 向量化失败（接口不可用、限流、余额不足等）。 */
    final class Failure extends Exception {
        public Failure(String message) {
            super(message);
        }

        public Failure(String message, Throwable cause) {
            super(message, cause);
        }
    }

    float[][] embed(List<String> texts) throws Failure, InterruptedException;
}
