package com.ftysync.core;

import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.List;

/**
 * 打包规则：哪些文件该进 bundle、怎么分组。
 *
 * <p>这个类被服务端和客户端<b>共用</b>，因为客户端必须能<b>自己算出</b>服务端的打包方式：
 * 清单里只写「有几个 bundle、每个的 sha 和大小」，不写「哪个文件在哪个 bundle 里」——
 * 后者会让清单多出两万多行，而规则本身几行代码就能复现。</p>
 *
 * <p>规则必须是确定性的：只依赖 (path, sha256, size) 且先按 path 排序，
 * 所以两端算出的分组一定相同。清单里的 {@code count} 就是用来对账的：
 * 数对不上说明两端规则不一致，客户端直接退回逐文件下载，而不是下载一堆用不上的 bundle。</p>
 */
public final class BundlePlan {

    /** 超过这个大小的文件不进 bundle：大文件本来一次请求就能取完，打包反而多一次拆包。 */
    public static final long SMALL_MAX_BYTES = 256L * 1024;

    /** 单个 bundle 的目标字节数。8 MB 在「请求数」与「单次失败代价」之间比较平衡。 */
    public static final long TARGET_BUNDLE_BYTES = 8L * 1024 * 1024;

    /** 单个 bundle 的成员数上限：防止几十万个小文件挤成一个超大归档。 */
    public static final int MAX_MEMBERS = 1000;

    private BundlePlan() {
    }

    /** 一组要打进同一个 bundle 的条目。 */
    public record Group(List<PackEntry> members) {
        public Group {
            members = members == null ? List.of() : List.copyOf(members);
        }

        public long bytes() {
            long total = 0;
            for (PackEntry entry : members) {
                total += entry.size();
            }
            return total;
        }
    }

    /**
     * 按确定性规则分组。
     *
     * @param entries 清单里的全部条目（顺序无所谓，内部会按 path 排序）
     * @return 只含成员数 ≥ 2 的组；单文件组没有打包价值，直接不返回
     */
    public static List<Group> plan(Collection<PackEntry> entries) {
        if (entries == null || entries.isEmpty()) {
            return List.of();
        }
        List<PackEntry> small = new ArrayList<>();
        for (PackEntry entry : entries) {
            if (entry != null && entry.size() <= SMALL_MAX_BYTES) {
                small.add(entry);
            }
        }
        small.sort(Comparator.comparing(PackEntry::path));

        List<Group> groups = new ArrayList<>();
        List<PackEntry> current = new ArrayList<>();
        long currentBytes = 0;
        for (PackEntry entry : small) {
            current.add(entry);
            currentBytes += entry.size();
            if (currentBytes >= TARGET_BUNDLE_BYTES || current.size() >= MAX_MEMBERS) {
                if (current.size() >= 2) {
                    groups.add(new Group(current));
                }
                current = new ArrayList<>();
                currentBytes = 0;
            }
        }
        if (current.size() >= 2) {
            groups.add(new Group(current));
        }
        return List.copyOf(groups);
    }
}
