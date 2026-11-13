package com.ftysync.core;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class BundleFormatTest {

    @TempDir
    Path dir;

    private Path file(String name, String content) throws IOException {
        Path path = dir.resolve(name);
        Files.writeString(path, content, StandardCharsets.UTF_8);
        return path;
    }

    private BundleFormat.Member member(String name, String content) throws IOException {
        Path path = file(name, content);
        return new BundleFormat.Member(Hash.sha256(path), path);
    }

    @Test
    void roundTripsSingleFile() throws IOException {
        BundleFormat.Member a = member("a.txt", "hello");
        byte[] data = BundleFormat.build(List.of(a));

        List<BundleFormat.IndexEntry> index = BundleFormat.readIndex(data);
        assertEquals(1, index.size());
        assertEquals(a.sha256(), index.get(0).sha256());
        assertEquals(5, index.get(0).size());
        assertArrayEquals("hello".getBytes(StandardCharsets.UTF_8), BundleFormat.slice(data, index.get(0)));
    }

    @Test
    void roundTripsManyFilesInOrder() throws IOException {
        List<BundleFormat.Member> members = new ArrayList<>();
        for (int i = 0; i < 20; i++) {
            members.add(member("f" + i + ".txt", "content-" + i));
        }
        byte[] data = BundleFormat.build(members);
        List<BundleFormat.IndexEntry> index = BundleFormat.readIndex(data);

        assertEquals(20, index.size());
        for (int i = 0; i < 20; i++) {
            assertArrayEquals(("content-" + i).getBytes(StandardCharsets.UTF_8),
                    BundleFormat.slice(data, index.get(i)));
        }
    }

    @Test
    void emptyFileIsSupported() throws IOException {
        BundleFormat.Member a = member("empty.txt", "");
        byte[] data = BundleFormat.build(List.of(a));
        List<BundleFormat.IndexEntry> index = BundleFormat.readIndex(data);

        assertEquals(0, index.get(0).size());
        assertEquals(0, BundleFormat.slice(data, index.get(0)).length);
    }

    @Test
    void contentContainingNewlinesAndMagicSurvives() throws IOException {
        // 数据区里出现换行和魔数都不能影响解析——头长度是显式给出的
        String tricky = "FTYB1\n123\n\nnot a header\n";
        BundleFormat.Member a = member("tricky.txt", tricky);
        BundleFormat.Member b = member("after.txt", "after");

        byte[] data = BundleFormat.build(List.of(a, b));
        List<BundleFormat.IndexEntry> index = BundleFormat.readIndex(data);

        assertArrayEquals(tricky.getBytes(StandardCharsets.UTF_8), BundleFormat.slice(data, index.get(0)));
        assertArrayEquals("after".getBytes(StandardCharsets.UTF_8), BundleFormat.slice(data, index.get(1)));
    }

    @Test
    void buildIsDeterministic() throws IOException {
        List<BundleFormat.Member> members = List.of(member("a.txt", "aaa"), member("b.txt", "bbb"));

        byte[] first = BundleFormat.build(members);
        byte[] second = BundleFormat.build(members);

        assertArrayEquals(first, second, "同样的成员与顺序必须产生同样的字节，否则内容寻址会失效");
        assertEquals(Hash.sha256(first), Hash.sha256(second));
    }

    @Test
    void rejectsWrongMagic() throws IOException {
        byte[] data = BundleFormat.build(List.of(member("a.txt", "x")));
        data[0] = 'X';

        IllegalArgumentException e = assertThrows(IllegalArgumentException.class, () -> BundleFormat.readIndex(data));
        assertTrue(e.getMessage().contains("魔数"), e.getMessage());
    }

    @Test
    void rejectsTruncatedFile() throws IOException {
        byte[] data = BundleFormat.build(List.of(member("a.txt", "hello")));
        byte[] truncated = new byte[data.length - 2];
        System.arraycopy(data, 0, truncated, 0, truncated.length);

        assertThrows(IllegalArgumentException.class, () -> BundleFormat.readIndex(truncated));
    }

    @Test
    void rejectsTooShortFile() {
        assertThrows(IllegalArgumentException.class, () -> BundleFormat.readIndex(new byte[2]));
    }

    @Test
    void rejectsNonNumericHeaderLength() {
        byte[] data = "FTYB1\nabc\n{}".getBytes(StandardCharsets.UTF_8);

        IllegalArgumentException e = assertThrows(IllegalArgumentException.class, () -> BundleFormat.readIndex(data));
        assertTrue(e.getMessage().contains("头长度"), e.getMessage());
    }

    @Test
    void rejectsHeaderLengthBeyondFile() {
        byte[] data = "FTYB1\n9999\n{}".getBytes(StandardCharsets.UTF_8);

        assertThrows(IllegalArgumentException.class, () -> BundleFormat.readIndex(data));
    }

    @Test
    void sliceRejectsOutOfBoundsEntry() throws IOException {
        byte[] data = BundleFormat.build(List.of(member("a.txt", "hello")));
        String bogusSha = Hash.sha256("x".getBytes(StandardCharsets.UTF_8));
        BundleFormat.IndexEntry bogus = new BundleFormat.IndexEntry(bogusSha, 999, 0);

        assertThrows(IllegalArgumentException.class, () -> BundleFormat.slice(data, bogus));
    }

    @Test
    void memberRejectsBadSha() {
        assertThrows(IllegalArgumentException.class,
                () -> new BundleFormat.Member("not-a-hash", dir.resolve("x")));
    }

    @Test
    void memberNormalizesUppercaseSha() throws IOException {
        Path path = file("a.txt", "x");
        BundleFormat.Member member = new BundleFormat.Member(Hash.sha256(path).toUpperCase(), path);

        assertEquals(Hash.sha256(path), member.sha256());
    }
}
