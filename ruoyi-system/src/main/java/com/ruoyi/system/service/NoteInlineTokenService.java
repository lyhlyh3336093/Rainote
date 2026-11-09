package com.ruoyi.system.service;

import com.ruoyi.system.domain.NoteInlineToken;
import com.ruoyi.system.domain.NoteInlineTokenMapping;
import com.ruoyi.system.domain.NoteInlineTokenRebuildResult;

import java.util.List;

/**
 * 行内引用令牌共享服务——笔记正文行内引用的序列化、解析与重建统一实现。
 * <p>
 * 任何导出/导入链路调用同一实现，不允许各链路自造解析（origin R6）。
 * <p>
 * 令牌语法规范（冻结）：
 * <ul>
 *   <li>URI 形态：{@code [可读文本](rainote://semantic?...) 或 [可读文本](rainote://anchor?...)}</li>
 *   <li>semantic 载荷参数：link/note/block/table/record/column/t/n（item 不入令牌，
 *       重建时由目标表 NoteDwtableItem 派生）</li>
 *   <li>anchor 载荷参数：id/title</li>
 *   <li>query 值 RFC 3986 percent-encoding；可读文本转义 {@code \] \) \[ \\}；
 *       字面 {@code rainote://} 以前缀反斜杠逃逸</li>
 * </ul>
 */
public interface NoteInlineTokenService {

    /**
     * 序列化：将块文本中的 HTML 锚点转写为 URI 令牌（纯文本链路导出）。
     * <p>
     * 处理两类元素：
     * <ul>
     *   <li>语义锚点 {@code <a data-type="semantic">} → {@code [锚词](rainote://semantic?...)}</li>
     *   <li>页面导航锚点 {@code <c id=...>} → {@code [标题](rainote://anchor?id=...&title=...)}</li>
     * </ul>
     * 不含锚点标记的文本原样返回（快速过滤，避免 Jsoup round-trip 损坏无关内容）。
     * 目标侧可读标识（t/n）经数据库解析；悬空引用（目标已不存在）时相应参数省略，
     * 由导入侧按降级语义处理。
     *
     * @param blockHtml 块文本（HTML 片段）
     * @return 转写后的文本；无锚点时原样返回
     */
    String serialize(String blockHtml);

    /**
     * 解析（双入口）：优先识别 HTML 锚点（含存量形态），其次解析 URI 令牌。
     *
     * @param text 块文本（HTML 片段或含令牌的纯文本）
     * @return 解析出的令牌清单（按出现顺序）；畸形令牌不抛异常，由调用方
     *         结合 {@link #rebuild} 的报告处理
     */
    List<NoteInlineToken> parse(String text);

    /**
     * 重建：解析正文中的引用令牌/锚点，双轨解析目标（ID 映射优先 → 名称回退），
     * 重建 NoteNotelink 行并还原正文锚点元素；解析失败的令牌降级为纯文本。
     * <p>
     * 重建写入口：备份/还原写锁被持有时拒绝（{@code BackupLockUtil.checkNotLocked()}）。
     * 语义引用重建保留原行 id（仅当原行已不存在）；linkNoteId 由目标表归属派生；
     * linkItemId 由目标表 NoteDwtableItem 按 (columnId, recordId) 派生。
     *
     * @param text           块文本（HTML 锚点形态或 URI 令牌形态均可）
     * @param currentNoteId  当前（导入目标）笔记 id——来源侧 note 不可映射时的落点
     * @param currentBlockId 当前块 id——来源侧 block 不可映射时的落点
     * @param mapping        ID 映射上下文（跨实例场景传空映射，走名称回退）
     * @return 重建后的正文 + 全量处置报告（RESTORED / RELOCATED / DEGRADED）
     */
    NoteInlineTokenRebuildResult rebuild(String text, Long currentNoteId, Long currentBlockId,
                                         NoteInlineTokenMapping mapping);

    /**
     * 重建（跨块去重变体）：链路逐块调用时传入笔记级已用页内锚点 id 集合，
     * 使页面导航锚点的 id 冲突检测跨块生效（同笔记内重复 id 均降级报告）。
     * 调用方在块间复用同一集合；不关心跨块去重时用 4 参重载。
     */
    NoteInlineTokenRebuildResult rebuild(String text, Long currentNoteId, Long currentBlockId,
                                         NoteInlineTokenMapping mapping, java.util.Set<String> seenPageAnchorIds);
}
