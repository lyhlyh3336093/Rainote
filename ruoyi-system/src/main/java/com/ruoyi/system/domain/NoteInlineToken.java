package com.ruoyi.system.domain;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * 行内引用令牌（Inline Reference Token）——笔记正文里行内引用的规范序列化结构。
 * <p>
 * 一个令牌 = 引用类型（semantic 语义引用 / anchor 页面导航锚点）+ 机读载荷 + 可读文本。
 * 两个物理形态语义等价、可互换：HTML 锚点形态（{@code <a data-type="semantic">} 与
 * {@code <c id=...>} 原样）与 URI 令牌形态（{@code [可读文本](rainote://<type>?<query>)}）。
 * <p>
 * 令牌语法规范（冻结，见需求文档 docs/brainstorms/2026-11-06-inline-reference-token-requirements.md）：
 * <ul>
 *   <li>semantic 载荷：{@code link}(NoteNotelink 行 id)、{@code note}/{@code block}(来源侧)、
 *       {@code table}/{@code record}/{@code column}/{@code item}(目标侧)、
 *       {@code t}(目标表归属笔记名)与{@code n}(记录显示名)——名称回退匹配键恒为 t+n 组合；</li>
 *   <li>anchor 载荷：{@code id}(锚点 id)与{@code title}(标题)；</li>
 *   <li>query 值按 RFC 3986 percent-encoding；可读文本内 {@code ]}→{@code \]}、
 *       {@code )}→{@code \)}、{@code [}→{@code \[}、{@code \}→{@code \\}；</li>
 *   <li>正文中字面 {@code rainote://} 以前缀反斜杠逃逸，未逃逸的一律按令牌解析。</li>
 * </ul>
 */
public class NoteInlineToken {

    /** 语义引用类型：笔记正文锚点指向多维表格单元格（NoteNotelink 本体） */
    public static final String TYPE_SEMANTIC = "semantic";

    /** 页面导航锚点类型：页内跳转，自包含（id + title） */
    public static final String TYPE_ANCHOR = "anchor";

    /** 引用类型：{@link #TYPE_SEMANTIC} 或 {@link #TYPE_ANCHOR} */
    private String tokenType;

    /** 机读载荷（保持写入顺序）；值为字符串，id 一律十进制 */
    private Map<String, String> payload = new LinkedHashMap<>();

    /** 可读文本（已 unescape 的原始可见文本，语义引用为锚词） */
    private String readableText;

    /** 来源 HTML 片段（serialize 前的原始锚点元素；从 URI 令牌解析时为 null） */
    private String sourceHtml;

    public NoteInlineToken() {
    }

    public NoteInlineToken(String tokenType, Map<String, String> payload, String readableText) {
        this.tokenType = tokenType;
        if (payload != null) {
            this.payload = new LinkedHashMap<>(payload);
        }
        this.readableText = readableText;
    }

    public String getTokenType() {
        return tokenType;
    }

    public void setTokenType(String tokenType) {
        this.tokenType = tokenType;
    }

    public Map<String, String> getPayload() {
        return payload;
    }

    public void setPayload(Map<String, String> payload) {
        this.payload = payload;
    }

    public String getPayloadValue(String key) {
        return payload != null ? payload.get(key) : null;
    }

    public void putPayload(String key, String value) {
        if (value != null && !value.isEmpty()) {
            this.payload.put(key, value);
        }
    }

    public String getReadableText() {
        return readableText;
    }

    public void setReadableText(String readableText) {
        this.readableText = readableText;
    }

    public String getSourceHtml() {
        return sourceHtml;
    }

    public void setSourceHtml(String sourceHtml) {
        this.sourceHtml = sourceHtml;
    }

    @Override
    public String toString() {
        return "NoteInlineToken{type=" + tokenType + ", payload=" + payload
                + ", readable=" + readableText + "}";
    }
}
