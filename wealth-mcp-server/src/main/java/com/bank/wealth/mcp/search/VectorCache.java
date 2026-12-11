package com.bank.wealth.mcp.search;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.Base64;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.Map;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * 文档向量的本地缓存：文本摘要 → 向量。同一份知识库重启后不必重新调用嵌入接口。
 * 缓存键（模型名 + 维度）变化时整份作废，避免不同模型的向量放在一起比较。
 */
final class VectorCache {
    private static final Logger log = LoggerFactory.getLogger(VectorCache.class);
    private static final ObjectMapper MAPPER = new ObjectMapper();

    private final Path file;

    VectorCache(Path file) {
        this.file = file;
    }

    static String digest(String text) {
        try {
            return HexFormat.of().formatHex(
                    MessageDigest.getInstance("SHA-256").digest(text.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    /** 读不到、格式不对或缓存键不一致时返回空表，按未缓存处理。 */
    Map<String, float[]> load(String cacheKey) {
        if (!Files.isRegularFile(file)) {
            return new LinkedHashMap<>();
        }
        try {
            var root = MAPPER.readTree(file.toFile());
            if (!cacheKey.equals(root.path("cache_key").asText(null))) {
                return new LinkedHashMap<>();
            }
            Map<String, float[]> out = new LinkedHashMap<>();
            var vectors = root.path("vectors");
            vectors.fieldNames().forEachRemaining(id -> out.put(id, decode(vectors.get(id).asText())));
            return out;
        } catch (IOException | IllegalArgumentException e) {
            log.warn("向量缓存 {} 读取失败，将重新生成: {}", file, e.toString());
            return new LinkedHashMap<>();
        }
    }

    void save(String cacheKey, Map<String, float[]> vectors) throws IOException {
        Files.createDirectories(file.toAbsolutePath().getParent());
        ObjectNode root = MAPPER.createObjectNode();
        root.put("cache_key", cacheKey);
        ObjectNode node = root.putObject("vectors");
        vectors.forEach((id, v) -> node.put(id, encode(v)));
        Path tmp = file.resolveSibling(file.getFileName() + ".tmp");
        MAPPER.writeValue(tmp.toFile(), root);
        Files.move(tmp, file, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
    }

    /** float 数组按 big-endian 字节编码后再转 Base64，比 JSON 数组省三分之二的空间。 */
    private static String encode(float[] v) {
        ByteBuffer b = ByteBuffer.allocate(4 * v.length);
        b.asFloatBuffer().put(v);
        return Base64.getEncoder().encodeToString(b.array());
    }

    private static float[] decode(String s) {
        byte[] bytes = Base64.getDecoder().decode(s);
        if (bytes.length % 4 != 0 || bytes.length == 0) {
            throw new IllegalArgumentException("向量字节数不是 4 的倍数");
        }
        float[] v = new float[bytes.length / 4];
        ByteBuffer.wrap(bytes).asFloatBuffer().get(v);
        return v;
    }
}
