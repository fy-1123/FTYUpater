package com.ftysync.core;

import com.google.gson.annotations.SerializedName;

import java.util.Objects;

/**
 * 清单里对一个小文件归档的引用。
 *
 * <p>只写「这个 bundle 是谁、多大、有几个成员」——<b>不写</b>成员清单。
 * 成员归属由 {@link BundlePlan} 的确定性规则从 {@code files} 数组推出来，
 * 两端算法一致，所以清单不必重复两万行。</p>
 *
 * @param sha256 bundle 归档本身的 SHA256（内容寻址，下载地址 = /api/v1/files/&lt;sha256&gt;）
 * @param size   归档字节数
 * @param count  成员数；客户端用它和自己的分组结果对账
 */
public record BundleRef(@SerializedName("sha256") String sha256,
                        @SerializedName("size") long size,
                        @SerializedName("count") int count) {

    public BundleRef {
        sha256 = Hash.normalize(sha256);
        if (size < 0) {
            throw new IllegalArgumentException("bundle 大小不能为负: " + size);
        }
        if (count < 0) {
            throw new IllegalArgumentException("bundle 成员数不能为负: " + count);
        }
        Objects.requireNonNull(sha256, "sha256");
    }
}
