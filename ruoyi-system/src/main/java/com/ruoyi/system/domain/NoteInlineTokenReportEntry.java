package com.ruoyi.system.domain;

/**
 * 行内引用令牌重建的处置报告条目（沿用 LinkFailure 结构模式）。
 * <p>
 * 报告为全量处置清单：每个被处理的令牌一条（RESTORED / RELOCATED / DEGRADED），
 * DEGRADED 条目即失败项——降级为纯文本，不阻断笔记主体导入。
 */
public class NoteInlineTokenReportEntry {

    /** ID 映射精确重建成功 */
    public static final String ACTION_RESTORED = "RESTORED";
    /** 名称回退重定位成功（唯一命中可能错误，须可事后审计） */
    public static final String ACTION_RELOCATED = "RELOCATED";
    /** 解析失败，令牌降级为纯文本 */
    public static final String ACTION_DEGRADED = "DEGRADED";

    /** 来源块 id（调用方传入的当前块上下文） */
    private Long blockId;

    /** 令牌原文（URI 形态或锚点 HTML 摘要） */
    private String tokenText;

    /** 原因说明（降级原因 / 重定位匹配键等） */
    private String reason;

    /** 处置动作：RESTORED / RELOCATED / DEGRADED */
    private String action;

    public NoteInlineTokenReportEntry() {
    }

    public NoteInlineTokenReportEntry(Long blockId, String tokenText, String reason, String action) {
        this.blockId = blockId;
        this.tokenText = tokenText;
        this.reason = reason;
        this.action = action;
    }

    public Long getBlockId() {
        return blockId;
    }

    public void setBlockId(Long blockId) {
        this.blockId = blockId;
    }

    public String getTokenText() {
        return tokenText;
    }

    public void setTokenText(String tokenText) {
        this.tokenText = tokenText;
    }

    public String getReason() {
        return reason;
    }

    public void setReason(String reason) {
        this.reason = reason;
    }

    public String getAction() {
        return action;
    }

    public void setAction(String action) {
        this.action = action;
    }
}
