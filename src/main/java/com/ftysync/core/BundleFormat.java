package com.ftysync.core;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

/**
 * 小文件打包格式（bundle）：把成百上千个几 KB 的文件拼进一个归档，一次请求取回。
 *
 * <p>为什么需要它：整合包里的 config / 枪包 / 资源包动辄两三万个文件，单个只有几 KB。
 * 每个文件一次 HTTP 请求时，耗时几乎全是往返延迟——实测对真实服务器，24,905 个文件
 * 光请求就要十几分钟，而它们的总大小才 1.3 GB。</p>
 *
 * <p>格式（全部小端无关，纯顺序读取）：</p>
 * <pre>
 * FTYB1\n                      魔数，换行结尾
 * &lt;头长度十进制&gt;\n              头 JSON 的字节数
 * &lt;头 JSON&gt;                    {"files":[{"sha256":"..","size":N}, ...]}
 * &lt;数据区&gt;                     各文件内容按头里的顺序首尾相接
 * </pre>
 *
 * <p>头里不存 offset：offset 由 size 累加得出，少一个可能对不上的字段。
 * 头长度显式给出，所以数据区里出现任何字节（包括换行、魔数）都不会歧义。</p>
 *
 * <p>这个格式是<b>内容确定</b>的：同样的成员、同样的顺序 → 同样的字节 → 同样的 SHA256。
 * 发布端依赖这一点：内容没变时不会反复产生新对象。</p>
 */
public final class BundleFormat {

    /** 魔数 + 版本。改格式必须同时改它，老客户端看到不认识的魔数会拒绝。 */
    public static final String MAGIC = "FTYB1";

    private BundleFormat() {
    }

    /** 打包成员：内容哈希 + 源文件。 */
    public record Member(String sha256, Path source) {
        public Member {
            sha256 = Hash.normalize(sha256);
        }
    }

    /** 头里的索引项：哈希 + 大小 + 数据区偏移。 */
    public record IndexEntry(String sha256, long size, int offset) {
    }

    /** 把若干文件拼成一个 bundle，返回完整字节。 */
    public static byte[] build(List<Member> members) throws IOException {
        List<HeaderItem> header = new ArrayList<>(members.size());
        ByteArrayOutputStream payload = new ByteArrayOutputStream();
        for (Member member : members) {
            byte[] data = Files.readAllBytes(member.source());
            header.add(new HeaderItem(member.sha256(), data.length));
            payload.write(data);
        }
        byte[] headerJson = Json.COMPACT.toJson(new Header(header)).getBytes(StandardCharsets.UTF_8);

        ByteArrayOutputStream out = new ByteArrayOutputStream(headerJson.length + payload.size() + 32);
        out.write(MAGIC.getBytes(StandardCharsets.UTF_8));
        out.write('\n');
        out.write(Integer.toString(headerJson.length).getBytes(StandardCharsets.UTF_8));
        out.write('\n');
        out.write(headerJson);
        out.write(payload.toByteArray());
        return out.toByteArray();
    }

    /** 读出索引（含数据区偏移）。格式非法时抛 {@link IllegalArgumentException}。 */
    public static List<IndexEntry> readIndex(byte[] data) {
        int magicEnd = MAGIC.length();
        if (data.length <= magicEnd + 2) {
            throw new IllegalArgumentException("bundle 太短");
        }
        String magic = new String(data, 0, magicEnd, StandardCharsets.UTF_8);
        if (!MAGIC.equals(magic)) {
            throw new IllegalArgumentException("不是 bundle 文件（魔数 " + magic + "）");
        }
        if (data[magicEnd] != '\n') {
            throw new IllegalArgumentException("bundle 魔数后缺少换行");
        }
        int lineStart = magicEnd + 1;
        int lineEnd = indexOf(data, (byte) '\n', lineStart);
        if (lineEnd < 0) {
            throw new IllegalArgumentException("bundle 缺少头长度");
        }
        int headerLength;
        try {
            headerLength = Integer.parseInt(new String(data, lineStart, lineEnd - lineStart, StandardCharsets.UTF_8));
        } catch (NumberFormatException e) {
            throw new IllegalArgumentException("bundle 头长度非法", e);
        }
        int headerStart = lineEnd + 1;
        if (headerLength < 0 || headerStart + headerLength > data.length) {
            throw new IllegalArgumentException("bundle 头长度超出文件");
        }
        String headerJson = new String(data, headerStart, headerLength, StandardCharsets.UTF_8);
        Header header;
        try {
            header = Json.GSON.fromJson(headerJson, Header.class);
        } catch (RuntimeException e) {
            throw new IllegalArgumentException("bundle 头 JSON 解析失败", e);
        }
        if (header == null || header.files() == null) {
            throw new IllegalArgumentException("bundle 头缺少 files");
        }
        int offset = headerStart + headerLength;
        List<IndexEntry> entries = new ArrayList<>(header.files().size());
        for (HeaderItem item : header.files()) {
            if (item == null || item.sha256() == null || item.size() < 0) {
                throw new IllegalArgumentException("bundle 头含非法条目");
            }
            entries.add(new IndexEntry(Hash.normalize(item.sha256()), item.size(), offset));
            offset += (int) item.size();
        }
        if (offset != data.length) {
            throw new IllegalArgumentException("bundle 长度不符：头声明 " + offset + "，实际 " + data.length);
        }
        return List.copyOf(entries);
    }

    /** 从 bundle 字节里切出某一项的内容。 */
    public static byte[] slice(byte[] data, IndexEntry entry) {
        int end = entry.offset() + (int) entry.size();
        if (entry.offset() < 0 || end > data.length) {
            throw new IllegalArgumentException("bundle 索引越界: " + entry.sha256());
        }
        byte[] out = new byte[(int) entry.size()];
        System.arraycopy(data, entry.offset(), out, 0, out.length);
        return out;
    }

    private static int indexOf(byte[] data, byte needle, int from) {
        for (int i = from; i < data.length; i++) {
            if (data[i] == needle) {
                return i;
            }
        }
        return -1;
    }

    private record Header(List<HeaderItem> files) {
    }

    private record HeaderItem(String sha256, long size) {
    }
}
