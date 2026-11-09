package com.ruoyi.system.domain;

import java.util.ArrayList;
import java.util.List;

/**
 * 行内引用令牌重建结果：还原后的正文 + 全量处置报告清单。
 */
public class NoteInlineTokenRebuildResult {

    /** 重建后的正文（锚点元素还原 / 令牌降级为纯文本） */
    private String rebuiltText;

    /** 全量处置报告（每个被处理令牌一条） */
    private List<NoteInlineTokenReportEntry> reports = new ArrayList<>();

    public NoteInlineTokenRebuildResult() {
    }

    public NoteInlineTokenRebuildResult(String rebuiltText, List<NoteInlineTokenReportEntry> reports) {
        this.rebuiltText = rebuiltText;
        this.reports = reports;
    }

    public String getRebuiltText() {
        return rebuiltText;
    }

    public void setRebuiltText(String rebuiltText) {
        this.rebuiltText = rebuiltText;
    }

    public List<NoteInlineTokenReportEntry> getReports() {
        return reports;
    }

    public void setReports(List<NoteInlineTokenReportEntry> reports) {
        this.reports = reports;
    }
}
