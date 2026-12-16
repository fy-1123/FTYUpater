package com.ftysync.core;

import org.junit.jupiter.api.Test;

import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * {@link Addresses} 的规整行为。
 *
 * <p>为什么值得测：这里每一个分支都对应一次真实的「地址看起来没问题、客户端就是连不上」。
 * 尤其是 IPv6——{@code URI} 对 {@code http://::1:8081} 不报错但主机名是 null，
 * 一旦规整逻辑放宽或收紧错了，症状都是「同步源莫名其妙不可用」，很难倒推回来。</p>
 */
class AddressesTest {

    @Test
    void stripsIpv6Brackets() {
        assertEquals("::1", Addresses.stripBrackets("[::1]"));
        assertEquals("2001:db8::1", Addresses.stripBrackets("[2001:db8::1]"));
        assertEquals("127.0.0.1", Addresses.stripBrackets("127.0.0.1"));
        assertEquals("::1", Addresses.stripBrackets("  [::1]  "));
    }

    @Test
    void recognizesIpv6LiteralByColon() {
        assertTrue(Addresses.isIpv6Literal("::1"));
        assertTrue(Addresses.isIpv6Literal("[::1]"));
        assertTrue(Addresses.isIpv6Literal("2001:db8::1"));
        assertFalse(Addresses.isIpv6Literal("127.0.0.1"));
        assertFalse(Addresses.isIpv6Literal("example.com"));
        assertFalse(Addresses.isIpv6Literal(null));
    }

    @Test
    void bracketsIpv6ForUrl() {
        assertEquals("[::1]", Addresses.hostForUrl("::1"));
        assertEquals("[::1]", Addresses.hostForUrl("[::1]"));
        assertEquals("127.0.0.1", Addresses.hostForUrl("127.0.0.1"));
        assertEquals("example.com", Addresses.hostForUrl("example.com"));
    }

    @Test
    void buildsBaseUrlWithBrackets() {
        assertEquals("http://[::1]:8081", Addresses.baseUrl("::1", 8081));
        assertEquals("http://127.0.0.1:8081", Addresses.baseUrl("127.0.0.1", 8081));
    }

    @Test
    void keepsAlreadyValidUrl() {
        assertEquals(Optional.of("http://127.0.0.1:8081"),
                Addresses.normalizeBaseUrl("http://127.0.0.1:8081"));
        assertEquals(Optional.of("https://sync.example.com"),
                Addresses.normalizeBaseUrl("https://sync.example.com"));
    }

    @Test
    void trimsWhitespaceAndTrailingSlash() {
        assertEquals(Optional.of("http://127.0.0.1:8081"),
                Addresses.normalizeBaseUrl("  http://127.0.0.1:8081///  "));
    }

    @Test
    void addsMissingScheme() {
        // 服主手填地址时最常见的漏写
        assertEquals(Optional.of("http://127.0.0.1:8081"),
                Addresses.normalizeBaseUrl("127.0.0.1:8081"));
        assertEquals(Optional.of("http://sync.example.com"),
                Addresses.normalizeBaseUrl("sync.example.com"));
    }

    @Test
    void bracketsBareIpv6AddressWithoutPort() {
        // 末段不是数字，不可能是端口，整串就是地址
        assertEquals(Optional.of("http://[2001:db8::abcd]"),
                Addresses.normalizeBaseUrl("http://2001:db8::abcd"));
        // 末段是数字，但冒号前那一段以 ':' 结尾 —— 那个数字属于地址本身
        assertEquals(Optional.of("http://[::1]"),
                Addresses.normalizeBaseUrl("http://::1"));
    }

    @Test
    void refusesAmbiguousIpv6RatherThanGuessing() {
        // 这三种写法里的 "8081" 既可能是端口，也可能是 IPv6 地址的最后一段
        // （::1:8081 本身就是一个合法的 IPv6 地址）。猜错会让客户端连到完全
        // 不相干的地方，所以宁可让服主补上方括号。
        assertTrue(Addresses.normalizeBaseUrl("http://::1:8081").isEmpty());
        assertTrue(Addresses.normalizeBaseUrl("http://2001:db8::1:8081").isEmpty());
        assertTrue(Addresses.normalizeBaseUrl("::1:8081").isEmpty());
    }

    @Test
    void acceptsAlreadyBracketedIpv6WithPort() {
        assertEquals(Optional.of("http://[::1]:8081"),
                Addresses.normalizeBaseUrl("http://[::1]:8081"));
        assertEquals(Optional.of("http://[2001:db8::1]:8081/api/v1"),
                Addresses.normalizeBaseUrl("http://[2001:db8::1]:8081/api/v1"));
    }

    @Test
    void rejectsNonHttpSchemes() {
        assertTrue(Addresses.normalizeBaseUrl("ftp://example.com").isEmpty());
        assertTrue(Addresses.normalizeBaseUrl("file:///etc/passwd").isEmpty());
    }

    @Test
    void rejectsEmptyAndMalformed() {
        assertTrue(Addresses.normalizeBaseUrl(null).isEmpty());
        assertTrue(Addresses.normalizeBaseUrl("").isEmpty());
        assertTrue(Addresses.normalizeBaseUrl("   ").isEmpty());
        assertTrue(Addresses.normalizeBaseUrl("http://").isEmpty());
        assertTrue(Addresses.normalizeBaseUrl("http:///api").isEmpty());
    }
}
