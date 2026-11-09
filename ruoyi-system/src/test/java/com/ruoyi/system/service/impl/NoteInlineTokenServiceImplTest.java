package com.ruoyi.system.service.impl;

import com.ruoyi.system.domain.NoteInlineToken;
import com.ruoyi.system.service.NoteInlineTokenService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

/**
 * NoteInlineTokenServiceImpl 单元测试（U1 序列化器 + U2 解析器）。
 * <p>
 * 令牌语法规范（冻结）的编解码行为：serialize 转写、双入口解析、
 * 转义/逃逸往返、畸形令牌容忍。
 * <p>
 * 无 mapper 依赖场景（t/n 可读标识解析被跳过，载荷省略 t/n），
 * 直接 new 实例化测试——与 NoteBlockContentServiceImplTest 同一模式。
 */
class NoteInlineTokenServiceImplTest {

    private NoteInlineTokenService service;

    @BeforeEach
    void setUp() {
        // 构造器注入 + 无桩 mock：DB 依赖默认返回 null（t/n 富化省略、名称回退不可用），
        // 与纯文本单元测试场景一致
        service = new NoteInlineTokenServiceImpl(
                org.mockito.Mockito.mock(com.ruoyi.system.mapper.NoteDwtableMapper.class),
                org.mockito.Mockito.mock(com.ruoyi.system.mapper.NoteNoteMapper.class),
                org.mockito.Mockito.mock(com.ruoyi.system.mapper.NoteRecordMapper.class),
                org.mockito.Mockito.mock(com.ruoyi.system.mapper.NoteNotelinkMapper.class),
                org.mockito.Mockito.mock(com.ruoyi.system.mapper.NoteDwtableItemMapper.class));
    }

    // ============ U1 serialize：semantic 转写 ============

    /** 场景1：全属性语义锚点转写为 URI 令牌，query 值 percent-encoding 正确 */
    @Test
    void testSerialize_semanticAnchor_fullPayload() {
        String html = "前缀<a data-type=\"semantic\" data-link-id=\"100\" data-source-id=\"7\""
                + " data-block-id=\"88\" data-table-id=\"3\" data-record-id=\"42\""
                + " data-column-id=\"25\" data-owner-note-id=\"2\">[红门]</a>后缀";

        String out = service.serialize(html);

        // link/note/block/table/record/column 按序；item 不入令牌；t/n 无 mapper 省略。
        // 块文本是 HTML，& 经 Jsoup 序列化为 &amp;（parse 侧反转义）
        assertTrue(out.contains("(rainote://semantic?link=100&amp;note=7&amp;block=88&amp;table=3&amp;record=42&amp;column=25)"),
                "全属性令牌应按序转写，实际: " + out);
        assertFalse(out.contains("data-type=\"semantic\""), "锚点元素应被替换为令牌文本");
        assertTrue(out.startsWith("前缀"), "锚点前缀文本保留");
        assertTrue(out.endsWith("后缀"), "锚点后缀文本保留");
    }

    /** 场景2：legacy FORWARD 锚点（data-link-id 为空）仍可转写，link 参数省略 */
    @Test
    void testSerialize_legacyForwardAnchor_linkOmitted() {
        String html = "<a data-type=\"semantic\" data-link-id=\"\" data-source-id=\"7\""
                + " data-block-id=\"88\" data-table-id=\"3\" data-record-id=\"42\""
                + " data-column-id=\"\">[标题]</a>";

        String out = service.serialize(html);

        assertTrue(out.contains("(rainote://semantic?note=7&amp;block=88&amp;table=3&amp;record=42)"),
                "空 link/column 属性应省略参数，实际: " + out);
    }

    /** 场景3：query 值 percent-encoding（空格 → %20、+ → %2B，RFC 3986 而非表单编码） */
    @Test
    void testSerialize_percentEncoding() {
        String html = "正文<c id=\"kw\">关键词 A+B</c>结尾";

        String out = service.serialize(html);

        assertTrue(out.contains("title=%E5%85%B3%E9%94%AE%E8%AF%8D%20A%2BB"),
                "query 值中空格应编码为 %20、+ 应编码为 %2B，实际: " + out);
    }

    /** 场景4：页面导航锚点转写（自包含 id + title） */
    @Test
    void testSerialize_pageAnchor() {
        String html = "正文<c id=\"sec-1\">标题</c>结尾";

        String out = service.serialize(html);

        assertTrue(out.contains("(rainote://anchor?id=sec-1&amp;title=%E6%A0%87%E9%A2%98)"),
                "title 应 percent-encode，实际: " + out);
    }

    /** 场景5：可读文本特殊字符转义（] ) [ 与 \） */
    @Test
    void testSerialize_escapeReadable() {
        String html = "<a data-type=\"semantic\" data-link-id=\"100\" data-source-id=\"7\""
                + " data-block-id=\"88\" data-table-id=\"3\" data-record-id=\"42\">[a]b)c]</a>";

        String out = service.serialize(html);

        // strip 首尾 [ ] 后可读文本为 a]b)c，] 与 ) 均需转义
        assertTrue(out.contains("[a\\]b\\)c](rainote://semantic?"),
                "可读文本中的 ] 与 ) 应转义，实际: " + out);
    }

    /** 场景6：快速过滤——不含锚点标记的文本原样返回（无 Jsoup round-trip） */
    @Test
    void testSerialize_plainText_unchanged() {
        String plain = "普通文本 <b>加粗</b> & \"引号\" <div>块</div>";

        String out = service.serialize(plain);

        assertEquals(plain, out, "无锚点标记的文本应原样返回");
    }

    // ============ U2 parse：双入口解析 ============

    /** 场景7：HTML 锚点入口（存量形态）解析出 semantic 令牌 */
    @Test
    void testParse_htmlAnchorEntry() {
        String html = "<a data-type=\"semantic\" data-link-id=\"100\" data-source-id=\"7\""
                + " data-block-id=\"88\" data-table-id=\"3\" data-record-id=\"42\">[红门]</a>";

        List<NoteInlineToken> tokens = service.parse(html);

        assertEquals(1, tokens.size());
        NoteInlineToken token = tokens.get(0);
        assertEquals(NoteInlineToken.TYPE_SEMANTIC, token.getTokenType());
        assertEquals("100", token.getPayloadValue("link"));
        assertEquals("7", token.getPayloadValue("note"));
        assertEquals("88", token.getPayloadValue("block"));
        assertEquals("3", token.getPayloadValue("table"));
        assertEquals("42", token.getPayloadValue("record"));
        assertEquals("红门", token.getReadableText(), "strip 首尾中括号");
    }

    /** 场景8：URI 令牌入口解析（percent-decode 与反转义） */
    @Test
    void testParse_uriTokenEntry() {
        String text = "前缀[关键词 A](rainote://semantic?link=100&note=7&block=88&table=3&record=42&column=25)后缀";

        List<NoteInlineToken> tokens = service.parse(text);

        assertEquals(1, tokens.size());
        NoteInlineToken token = tokens.get(0);
        assertEquals(NoteInlineToken.TYPE_SEMANTIC, token.getTokenType());
        assertEquals("100", token.getPayloadValue("link"));
        assertEquals("关键词 A", token.getReadableText());
    }

    /** 场景9：双入口混排——HTML 锚点优先，URI 令牌次之 */
    @Test
    void testParse_dualEntry_order() {
        String text = "<a data-type=\"semantic\" data-link-id=\"1\" data-source-id=\"7\""
                + " data-block-id=\"88\" data-table-id=\"3\" data-record-id=\"42\">[甲]</a>"
                + "[乙](rainote://anchor?id=sec-1&title=%E6%A0%87%E9%A2%98)";

        List<NoteInlineToken> tokens = service.parse(text);

        assertEquals(2, tokens.size());
        assertEquals(NoteInlineToken.TYPE_SEMANTIC, tokens.get(0).getTokenType(), "HTML 入口优先");
        assertEquals(NoteInlineToken.TYPE_ANCHOR, tokens.get(1).getTokenType());
        assertEquals("sec-1", tokens.get(1).getPayloadValue("id"));
        assertEquals("标题", tokens.get(1).getPayloadValue("title"));
    }

    /** 场景10：畸形令牌——未知 type 不抛异常，type 保留原文（交由 rebuild 降级） */
    @Test
    void testParse_malformedUnknownType_tolerated() {
        String text = "[东西](rainote://unknown?link=1)";

        List<NoteInlineToken> tokens = service.parse(text);

        assertEquals(1, tokens.size());
        assertEquals("unknown", tokens.get(0).getTokenType(), "type 原文保留，由 rebuild 校验降级");
    }

    /** 场景11：畸形令牌——坏 query（无 k=v 结构）不抛异常，载荷置空 */
    @Test
    void testParse_malformedQuery_tolerated() {
        String text = "[东西](rainote://semantic?notapair)";

        List<NoteInlineToken> tokens = service.parse(text);

        assertEquals(1, tokens.size());
        assertTrue(tokens.get(0).getPayload().isEmpty(), "畸形 query 载荷置空");
    }

    /** 场景12：字面逃逸——\rainote:// 前缀的文本不按令牌解析 */
    @Test
    void testParse_literalEscapedUri_notParsed() {
        String text = "格式规范见 \\[示例](rainote://semantic?link=1) 说明";

        List<NoteInlineToken> tokens = service.parse(text);

        assertTrue(tokens.isEmpty(), "反斜杠逃逸的 URI 不应被解析为令牌");
    }

    /** 场景13：同枚目标被多枚令牌重复引用时各自独立解析 */
    @Test
    void testParse_duplicateTokens_independent() {
        String text = "[甲](rainote://semantic?link=1)与[乙](rainote://semantic?link=1)";

        List<NoteInlineToken> tokens = service.parse(text);

        assertEquals(2, tokens.size());
        assertEquals("甲", tokens.get(0).getReadableText());
        assertEquals("乙", tokens.get(1).getReadableText());
    }

    /** 场景14：null/空文本返回空清单 */
    @Test
    void testParse_nullAndEmpty() {
        assertTrue(service.parse(null).isEmpty());
        assertTrue(service.parse("").isEmpty());
    }

    // ============ 往返无损（serialize → parse） ============

    /** 场景15：转义往返无损——含 ] ) [ 特殊字符的可读文本（Covers origin AE5） */
    @Test
    void testRoundTrip_escapeChars_lossless() {
        String html = "<a data-type=\"semantic\" data-link-id=\"100\" data-source-id=\"7\""
                + " data-block-id=\"88\" data-table-id=\"3\" data-record-id=\"42\">[a]b)c]</a>";

        String serialized = service.serialize(html);
        List<NoteInlineToken> tokens = service.parse(serialized);

        assertEquals(1, tokens.size());
        assertEquals("a]b)c", tokens.get(0).getReadableText(), "特殊字符经转义往返后无损");
        assertEquals("100", tokens.get(0).getPayloadValue("link"));
    }

    /** 场景16：全链往返——semantic 锚点 serialize 后 parse 还原等价载荷 */
    @Test
    void testRoundTrip_semantic_payloadEquivalent() {
        String html = "前缀<a data-type=\"semantic\" data-link-id=\"100\" data-source-id=\"7\""
                + " data-block-id=\"88\" data-table-id=\"3\" data-record-id=\"42\""
                + " data-column-id=\"25\">[红门]</a>后缀";

        String serialized = service.serialize(html);
        List<NoteInlineToken> tokens = service.parse(serialized);

        assertEquals(1, tokens.size());
        NoteInlineToken token = tokens.get(0);
        assertEquals("100", token.getPayloadValue("link"));
        assertEquals("7", token.getPayloadValue("note"));
        assertEquals("88", token.getPayloadValue("block"));
        assertEquals("3", token.getPayloadValue("table"));
        assertEquals("42", token.getPayloadValue("record"));
        assertEquals("25", token.getPayloadValue("column"));
        assertEquals("红门", token.getReadableText());
    }
}
