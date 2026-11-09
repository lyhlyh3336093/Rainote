package com.ruoyi.system.service.impl;

import com.ruoyi.common.exception.ServiceException;
import com.ruoyi.system.domain.NoteDwtable;
import com.ruoyi.system.domain.NoteDwtableItem;
import com.ruoyi.system.domain.NoteInlineToken;
import com.ruoyi.system.domain.NoteInlineTokenMapping;
import com.ruoyi.system.domain.NoteInlineTokenReportEntry;
import com.ruoyi.system.domain.NoteInlineTokenRebuildResult;
import com.ruoyi.system.domain.NoteNotelink;
import com.ruoyi.system.domain.NoteNote;
import com.ruoyi.system.domain.NoteRecord;
import com.ruoyi.system.domain.vo.NoteRecordVo;
import com.ruoyi.system.mapper.NoteDwtableItemMapper;
import com.ruoyi.system.mapper.NoteDwtableMapper;
import com.ruoyi.system.mapper.NoteNoteMapper;
import com.ruoyi.system.mapper.NoteNotelinkMapper;
import com.ruoyi.system.mapper.NoteRecordMapper;
import com.ruoyi.system.service.BackupLockUtil;
import com.ruoyi.system.service.NoteInlineTokenService;
import org.jsoup.Jsoup;
import org.jsoup.nodes.Document;
import org.jsoup.nodes.Element;
import org.jsoup.nodes.TextNode;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;

import java.net.URLDecoder;
import java.net.URLEncoder;
import java.io.UnsupportedEncodingException;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 行内引用令牌共享服务实现。
 * <p>
 * Jsoup 解析 HTML（与 {@link NoteBlockContentServiceImpl} 同一快速过滤策略），
 * URI 令牌按冻结语法编解码。目标侧可读标识（t/n）经数据库解析，
 * 悬空引用时省略参数、由导入侧降级处理。
 */
@Service
public class NoteInlineTokenServiceImpl implements NoteInlineTokenService {

    private static final Logger log = LoggerFactory.getLogger(NoteInlineTokenServiceImpl.class);

    /** URI scheme 与类型常量（语法冻结） */
    public static final String TOKEN_SCHEME = "rainote://";

    /** Jsoup CSS 选择器：语义锚点与页面导航锚点 */
    private static final String SEMANTIC_ANCHOR_SELECTOR = "a[data-type=semantic]";
    private static final String PAGE_ANCHOR_SELECTOR = "c[id]";

    /** 快速过滤标记：不含任一标记的字符串直接跳过 */
    private static final String SEMANTIC_MARKER = "data-type=\"semantic\"";
    private static final String PAGE_ANCHOR_MARKER = "<c id=";
    private static final String URI_TOKEN_MARKER = TOKEN_SCHEME;

    /**
     * URI 令牌扫描：[可读文本](rainote://type?query)。
     * 可读文本允许反斜杠转义序列（\] \) \[ \\），不含未转义的中括号。
     */
    private static final Pattern URI_TOKEN_PATTERN = Pattern.compile(
            "\\[((?:[^\\\\\\[\\]]|\\\\.)*)\\]\\(rainote://([^?)]+)\\?([^)]*)\\)");

    /** query 参数名（semantic） */
    private static final String P_LINK = "link";
    private static final String P_NOTE = "note";
    private static final String P_BLOCK = "block";
    private static final String P_TABLE = "table";
    private static final String P_RECORD = "record";
    private static final String P_COLUMN = "column";
    private static final String P_TARGET_NOTE_NAME = "t";
    private static final String P_RECORD_NAME = "n";

    /** query 参数名（anchor） */
    private static final String P_ID = "id";
    private static final String P_TITLE = "title";

    @Autowired
    private NoteDwtableMapper noteDwtableMapper;

    @Autowired
    private NoteNoteMapper noteNoteMapper;

    @Autowired
    private NoteRecordMapper noteRecordMapper;

    @Autowired
    private NoteNotelinkMapper noteNotelinkMapper;

    @Autowired
    private NoteDwtableItemMapper noteDwtableItemMapper;

    // ============ serialize（导出侧） ============

    @Override
    public String serialize(String blockHtml) {
        if (blockHtml == null || blockHtml.isEmpty()) {
            return blockHtml;
        }
        // 快速过滤：不含任何锚点/令牌标记的字符串直接跳过，避免 Jsoup round-trip 损坏
        if (!blockHtml.contains(SEMANTIC_MARKER) && !blockHtml.contains(PAGE_ANCHOR_MARKER)) {
            return blockHtml;
        }
        Document doc = Jsoup.parse(blockHtml);
        doc.outputSettings().prettyPrint(false);
        boolean changed = false;

        for (Element anchor : doc.select(SEMANTIC_ANCHOR_SELECTOR)) {
            NoteInlineToken token = semanticTokenFromAnchor(anchor);
            if (token != null) {
                anchor.replaceWith(new TextNode(tokenToText(token)));
                changed = true;
            }
        }
        for (Element pageAnchor : doc.select(PAGE_ANCHOR_SELECTOR)) {
            NoteInlineToken token = anchorTokenFromElement(pageAnchor);
            if (token != null) {
                pageAnchor.replaceWith(new TextNode(tokenToText(token)));
                changed = true;
            }
        }
        if (!changed) {
            return blockHtml;
        }
        return doc.body().html();
    }

    /**
     * 从语义锚点元素构建令牌。
     * 载荷映射：link←data-link-id、note←data-source-id、block←data-block-id、
     * table←data-table-id、record←data-record-id、column←data-column-id（空属性省略）。
     * item 不入令牌（重建时由目标表 NoteDwtableItem 派生）。
     * t/n 为目标侧可读标识，悬空引用时省略。
     */
    private NoteInlineToken semanticTokenFromAnchor(Element anchor) {
        String readable = stripBracket(anchor.text());
        NoteInlineToken token = new NoteInlineToken(NoteInlineToken.TYPE_SEMANTIC,
                new LinkedHashMap<>(), readable);
        token.setSourceHtml(anchor.outerHtml());
        token.putPayload(P_LINK, anchor.attr("data-link-id"));
        token.putPayload(P_NOTE, anchor.attr("data-source-id"));
        token.putPayload(P_BLOCK, anchor.attr("data-block-id"));
        token.putPayload(P_TABLE, anchor.attr("data-table-id"));
        token.putPayload(P_RECORD, anchor.attr("data-record-id"));
        token.putPayload(P_COLUMN, anchor.attr("data-column-id"));
        resolveReadableTarget(token);
        return token;
    }

    /** 从页面导航锚点元素构建令牌（自包含：id + title） */
    private NoteInlineToken anchorTokenFromElement(Element pageAnchor) {
        String id = pageAnchor.id();
        if (id == null || id.isEmpty()) {
            return null;
        }
        String title = pageAnchor.text();
        NoteInlineToken token = new NoteInlineToken(NoteInlineToken.TYPE_ANCHOR,
                new LinkedHashMap<>(), title);
        token.setSourceHtml(pageAnchor.outerHtml());
        token.putPayload(P_ID, id);
        token.putPayload(P_TITLE, title);
        return token;
    }

    /**
     * 解析目标侧可读标识：t=目标表归属笔记名、n=记录显示名。
     * 悬空引用（表/笔记/记录已不存在）时省略对应参数——导入侧按降级语义处理。
     */
    private void resolveReadableTarget(NoteInlineToken token) {
        String tableId = token.getPayloadValue(P_TABLE);
        if (tableId == null || tableId.isEmpty()) {
            return;
        }
        try {
            long tableIdVal = Long.parseLong(tableId);
            if (noteDwtableMapper != null) {
                NoteDwtable table = noteDwtableMapper.selectNoteDwtableById(tableIdVal);
                if (table != null && table.getNoteId() != null && noteNoteMapper != null) {
                    NoteNote note = noteNoteMapper.selectNoteNoteById(table.getNoteId());
                    if (note != null && note.getTitle() != null && !note.getTitle().isEmpty()) {
                        token.putPayload(P_TARGET_NOTE_NAME, note.getTitle());
                    }
                }
            }
        } catch (NumberFormatException e) {
            log.warn("[INLINE-TOKEN] serialize: invalid table id, omit t/n, tableId={}", tableId);
            return;
        }
        String recordId = token.getPayloadValue(P_RECORD);
        if (recordId != null && !recordId.isEmpty() && noteRecordMapper != null) {
            try {
                NoteRecord record = noteRecordMapper.selectNoteRecordById(Long.parseLong(recordId));
                if (record != null && record.getName() != null && !record.getName().isEmpty()) {
                    token.putPayload(P_RECORD_NAME, record.getName());
                }
            } catch (NumberFormatException e) {
                log.warn("[INLINE-TOKEN] serialize: invalid record id, omit n, recordId={}", recordId);
            }
        }
    }

    // ============ parse（导入侧，双入口） ============

    @Override
    public List<NoteInlineToken> parse(String text) {
        List<NoteInlineToken> tokens = new ArrayList<>();
        if (text == null || text.isEmpty()) {
            return tokens;
        }
        // 入口一：HTML 锚点优先（含存量形态）
        if (text.contains(SEMANTIC_MARKER) || text.contains(PAGE_ANCHOR_MARKER)) {
            Document doc = Jsoup.parse(text);
            for (Element anchor : doc.select(SEMANTIC_ANCHOR_SELECTOR)) {
                NoteInlineToken token = semanticTokenFromAnchor(anchor);
                if (token != null) {
                    tokens.add(token);
                }
            }
            for (Element pageAnchor : doc.select(PAGE_ANCHOR_SELECTOR)) {
                NoteInlineToken token = anchorTokenFromElement(pageAnchor);
                if (token != null) {
                    tokens.add(token);
                }
            }
        }
        // 入口二：URI 令牌（未逃逸的一律按令牌解析；畸形令牌保留 type 原文交由 rebuild 降级）。
        // 块文本是 HTML：serialize 产出的令牌经 Jsoup 序列化后 & 变为 &amp;，
        // 扫描前先做 HTML 实体反转义（令牌值 percent-encoded，不含实体字符，反转义安全）。
        // scheme 本身无 & < > 字符，原始文本必含字面 rainote://，快速过滤用原始文本即可。
        if (text.contains(URI_TOKEN_MARKER)) {
            collectUriTokens(text, tokens);
        }
        return tokens;
    }

    /** 扫描文本中的 URI 令牌（跳过反斜杠逃逸的字面出现） */
    private void collectUriTokens(String rawText, List<NoteInlineToken> tokens) {
        String text = org.jsoup.parser.Parser.unescapeEntities(rawText, false);
        Matcher matcher = URI_TOKEN_PATTERN.matcher(text);
        int lastEnd = 0;
        while (matcher.find()) {
            // 令牌起点前一个字符是未转义的反斜杠 → 字面逃逸，跳过
            int start = matcher.start();
            if (start > 0 && text.charAt(start - 1) == '\\' && !isEscapedBackslash(text, start - 1)) {
                continue;
            }
            lastEnd = matcher.end();
            String readable = unescapeReadable(matcher.group(1));
            String type = matcher.group(2);
            String query = matcher.group(3);

            NoteInlineToken token = new NoteInlineToken(type, new LinkedHashMap<>(), readable);
            if (!parseQuery(token, query)) {
                // 畸形 query：载荷置空，type 保留原文，交由 rebuild 降级+报告
                token.setPayload(new LinkedHashMap<>());
            }
            tokens.add(token);
        }
    }

    /** 判断 text[pos] 的反斜杠自身是否被转义（偶数个连续反斜杠结尾则为真转义） */
    private boolean isEscapedBackslash(String text, int pos) {
        int count = 0;
        int i = pos - 1;
        while (i >= 0 && text.charAt(i) == '\\') {
            count++;
            i--;
        }
        return count % 2 == 1;
    }

    /**
     * 解析 query 到载荷。RFC 3986 percent-decode。
     *
     * @return query 是否结构合法（k=v 形态；未知参数名容忍并保留，由 rebuild 校验）
     */
    private boolean parseQuery(NoteInlineToken token, String query) {
        if (query == null || query.isEmpty()) {
            return false;
        }
        for (String pair : query.split("&")) {
            if (pair.isEmpty()) {
                return false;
            }
            int eq = pair.indexOf('=');
            if (eq <= 0) {
                return false;
            }
            String key = percentDecode(pair.substring(0, eq));
            String value = percentDecode(pair.substring(eq + 1));
            if (key == null || value == null) {
                return false;
            }
            token.getPayload().put(key, value);
        }
        return true;
    }

    // ============ rebuild（导入侧：双轨解析 + 入库 + 还原） ============

    @Override
    public NoteInlineTokenRebuildResult rebuild(String text, Long currentNoteId, Long currentBlockId,
                                                NoteInlineTokenMapping mapping) {
        BackupLockUtil.checkNotLocked();
        NoteInlineTokenMapping ctx = mapping != null ? mapping : new NoteInlineTokenMapping();
        List<NoteInlineTokenReportEntry> reports = new ArrayList<>();
        if (text == null || text.isEmpty()) {
            return new NoteInlineTokenRebuildResult(text, reports);
        }
        if (!text.contains(SEMANTIC_MARKER) && !text.contains(PAGE_ANCHOR_MARKER)
                && !text.contains(URI_TOKEN_MARKER)) {
            return new NoteInlineTokenRebuildResult(text, reports);
        }

        // 入口一：HTML 锚点（含存量形态）——Jsoup 层原地改写或降级
        if (text.contains(SEMANTIC_MARKER) || text.contains(PAGE_ANCHOR_MARKER)) {
            text = rebuildHtmlAnchors(text, currentNoteId, currentBlockId, ctx, reports);
        }
        // 入口二：URI 令牌——字符串层替换（成功还原为锚点元素，失败降级为纯文本）
        if (text.contains(URI_TOKEN_MARKER)) {
            text = rebuildUriTokens(text, currentNoteId, currentBlockId, ctx, reports);
        }
        return new NoteInlineTokenRebuildResult(text, reports);
    }

    /** HTML 入口重建：语义锚点原地更新属性/降级，页面导航锚点做 id 冲突检查 */
    private String rebuildHtmlAnchors(String text, Long currentNoteId, Long currentBlockId,
                                      NoteInlineTokenMapping ctx, List<NoteInlineTokenReportEntry> reports) {
        Document doc = Jsoup.parse(text);
        doc.outputSettings().prettyPrint(false);
        for (Element anchor : doc.select(SEMANTIC_ANCHOR_SELECTOR)) {
            NoteInlineToken token = semanticTokenFromAnchor(anchor);
            SemanticResolution r = resolveSemantic(token, ctx, currentNoteId, currentBlockId);
            if (r.failure != null) {
                anchor.replaceWith(new TextNode(token.getReadableText()));
                reports.add(new NoteInlineTokenReportEntry(currentBlockId, token.getSourceHtml(),
                        r.failure, NoteInlineTokenReportEntry.ACTION_DEGRADED));
                continue;
            }
            Long finalId = rebuildSemanticRow(token, ctx, r);
            anchor.attr("data-link-id", String.valueOf(finalId));
            anchor.attr("data-table-id", String.valueOf(r.tableId));
            anchor.attr("data-record-id", String.valueOf(r.recordId));
            if (r.columnId != null) {
                anchor.attr("data-column-id", String.valueOf(r.columnId));
            } else {
                anchor.removeAttr("data-column-id");
            }
            if (r.linkNoteId != null) {
                anchor.attr("data-owner-note-id", String.valueOf(r.linkNoteId));
            }
            if (r.noteId != null) {
                anchor.attr("data-source-id", String.valueOf(r.noteId));
            }
            if (r.blockId != null) {
                anchor.attr("data-block-id", String.valueOf(r.blockId));
            }
            reports.add(new NoteInlineTokenReportEntry(currentBlockId, token.getSourceHtml(),
                    r.relocated ? "名称回退重定位: " + r.relocationDetail : "ID 映射精确重建",
                    r.relocated ? NoteInlineTokenReportEntry.ACTION_RELOCATED
                            : NoteInlineTokenReportEntry.ACTION_RESTORED));
        }
        // 页面导航锚点：同页 id 冲突检测，冲突者降级为纯文本（报告为全量处置清单）
        Set<String> seenIds = new HashSet<>();
        for (Element pageAnchor : doc.select(PAGE_ANCHOR_SELECTOR)) {
            String id = pageAnchor.id();
            if (!seenIds.add(id)) {
                pageAnchor.replaceWith(new TextNode(pageAnchor.text()));
                reports.add(new NoteInlineTokenReportEntry(currentBlockId, pageAnchor.outerHtml(),
                        "页内锚点 id 冲突: " + id, NoteInlineTokenReportEntry.ACTION_DEGRADED));
            } else {
                reports.add(new NoteInlineTokenReportEntry(currentBlockId, pageAnchor.outerHtml(),
                        "页面导航锚点直接还原", NoteInlineTokenReportEntry.ACTION_RESTORED));
            }
        }
        return doc.body().html();
    }

    /** URI 入口重建：逐枚令牌替换为锚点元素 HTML 或降级纯文本 */
    private String rebuildUriTokens(String text, Long currentNoteId, Long currentBlockId,
                                    NoteInlineTokenMapping ctx, List<NoteInlineTokenReportEntry> reports) {
        String unescaped = org.jsoup.parser.Parser.unescapeEntities(text, false);
        Matcher matcher = URI_TOKEN_PATTERN.matcher(unescaped);
        StringBuilder sb = new StringBuilder();
        int lastEnd = 0;
        Set<String> seenPageAnchorIds = new HashSet<>();
        while (matcher.find()) {
            int start = matcher.start();
            if (start > 0 && unescaped.charAt(start - 1) == '\\'
                    && !isEscapedBackslash(unescaped, start - 1)) {
                // 字面逃逸：保留原文（含反斜杠，由调用方决定是否还原显示）
                continue;
            }
            String readable = unescapeReadable(matcher.group(1));
            String type = matcher.group(2);
            String tokenText = matcher.group(0);
            NoteInlineToken token = new NoteInlineToken(type, new LinkedHashMap<>(), readable);
            boolean wellFormed = parseQuery(token, matcher.group(3));
            String replacement;
            if (!wellFormed) {
                replacement = readable;
                reports.add(new NoteInlineTokenReportEntry(currentBlockId, tokenText,
                        "令牌载荷畸形", NoteInlineTokenReportEntry.ACTION_DEGRADED));
            } else if (NoteInlineToken.TYPE_SEMANTIC.equals(type)) {
                SemanticResolution r = resolveSemantic(token, ctx, currentNoteId, currentBlockId);
                if (r.failure != null) {
                    replacement = readable;
                    reports.add(new NoteInlineTokenReportEntry(currentBlockId, tokenText,
                            r.failure, NoteInlineTokenReportEntry.ACTION_DEGRADED));
                } else {
                    Long finalId = rebuildSemanticRow(token, ctx, r);
                    replacement = buildSemanticAnchorHtml(r, token, finalId);
                    reports.add(new NoteInlineTokenReportEntry(currentBlockId, tokenText,
                            r.relocated ? "名称回退重定位: " + r.relocationDetail : "ID 映射精确重建",
                            r.relocated ? NoteInlineTokenReportEntry.ACTION_RELOCATED
                                    : NoteInlineTokenReportEntry.ACTION_RESTORED));
                }
            } else if (NoteInlineToken.TYPE_ANCHOR.equals(type)) {
                String id = token.getPayloadValue(P_ID);
                if (id == null || id.isEmpty() || !seenPageAnchorIds.add(id)) {
                    replacement = readable;
                    reports.add(new NoteInlineTokenReportEntry(currentBlockId, tokenText,
                            id == null || id.isEmpty() ? "页面导航令牌缺 id" : "页内锚点 id 冲突: " + id,
                            NoteInlineTokenReportEntry.ACTION_DEGRADED));
                } else {
                    replacement = buildPageAnchorHtml(id, readable);
                    reports.add(new NoteInlineTokenReportEntry(currentBlockId, tokenText,
                            "页面导航锚点直接还原", NoteInlineTokenReportEntry.ACTION_RESTORED));
                }
            } else {
                replacement = readable;
                reports.add(new NoteInlineTokenReportEntry(currentBlockId, tokenText,
                        "未知令牌类型: " + type, NoteInlineTokenReportEntry.ACTION_DEGRADED));
            }
            sb.append(unescaped, lastEnd, start).append(replacement);
            lastEnd = matcher.end();
        }
        sb.append(unescaped, lastEnd, unescaped.length());
        return sb.toString();
    }

    /**
     * 双轨目标解析：ID 映射精确命中 → 名称回退（t+n 匹配键）。
     * 失败时 resolution.failure 非空（降级原因）。
     */
    private SemanticResolution resolveSemantic(NoteInlineToken token, NoteInlineTokenMapping ctx,
                                               Long currentNoteId, Long currentBlockId) {
        SemanticResolution r = new SemanticResolution();
        Long tableId = ctx.resolve(ctx.getTableIds(), token.getPayloadValue(P_TABLE));
        Long recordId = ctx.resolve(ctx.getRecordIds(), token.getPayloadValue(P_RECORD));
        Long columnId = ctx.resolve(ctx.getColumnIds(), token.getPayloadValue(P_COLUMN));
        if (tableId != null && recordId != null) {
            r.tableId = tableId;
            r.recordId = recordId;
            r.columnId = columnId;
        } else {
            // 名称回退：t（目标表归属笔记名）+ n（记录显示名），匹配键恒为 t+n 组合
            String t = token.getPayloadValue(P_TARGET_NOTE_NAME);
            String n = token.getPayloadValue(P_RECORD_NAME);
            if (t == null || t.isEmpty()) {
                r.failure = "ID 不可解析且令牌无目标侧可读标识";
                return r;
            }
            if (noteNoteMapper == null || noteDwtableMapper == null || noteRecordMapper == null) {
                r.failure = "mapper 未注入，无法执行名称回退";
                return r;
            }
            NoteNote noteQuery = new NoteNote();
            noteQuery.setTitle(t);
            List<NoteNote> notes = noteNoteMapper.selectNoteNoteList(noteQuery);
            if (notes == null || notes.isEmpty()) {
                r.failure = "目标笔记不存在: " + t;
                return r;
            }
            if (notes.size() > 1) {
                r.failure = "目标笔记名歧义: " + t;
                return r;
            }
            NoteDwtable tableQuery = new NoteDwtable();
            tableQuery.setNoteId(notes.get(0).getId());
            List<NoteDwtable> tables = noteDwtableMapper.selectNoteDwtableList(tableQuery);
            if (tables == null || tables.isEmpty()) {
                r.failure = "目标笔记下无数据表: " + t;
                return r;
            }
            if (tables.size() > 1) {
                r.failure = "目标表歧义（归属笔记下多表）: " + t;
                return r;
            }
            Long resolvedTableId = tables.get(0).getId();
            NoteRecordVo recordQuery = new NoteRecordVo();
            recordQuery.setName(n);
            recordQuery.setDwtableId(resolvedTableId);
            List<NoteRecord> records = noteRecordMapper.selectNoteRecordList(recordQuery);
            if (records == null || records.isEmpty()) {
                r.failure = "目标记录不存在: " + n;
                return r;
            }
            if (records.size() > 1) {
                r.failure = "记录名歧义: " + n;
                return r;
            }
            r.tableId = resolvedTableId;
            r.recordId = records.get(0).getId();
            r.columnId = null; // 跨实例回退解析不出列——显式降级（linkColumnId/linkItemId 为空）
            r.relocated = true;
            r.relocationDetail = "t=" + t + ", n=" + n;
        }
        // linkItemId 派生：同实例路径经 NoteDwtableItem 按 (columnId, recordId) 查询；
        // 跨实例回退解析不出列时保持为空（RELOCATED 条目注明列/单元格未重连）
        if (r.columnId != null && noteDwtableItemMapper != null) {
            NoteDwtableItem cond = new NoteDwtableItem();
            cond.setDwtId(r.tableId);
            cond.setRecordId(r.recordId);
            cond.setColumnId(r.columnId);
            NoteDwtableItem item = noteDwtableItemMapper.selectNoteDwtableItemByRecordAndColumn(cond);
            if (item != null) {
                r.itemId = item.getId();
                r.itemValue = item.getValue();
            }
        }
        // linkNoteId 派生：目标数据表归属笔记（不入令牌载荷）
        if (noteDwtableMapper != null) {
            NoteDwtable table = noteDwtableMapper.selectNoteDwtableById(r.tableId);
            r.linkNoteId = table != null ? table.getNoteId() : null;
        }
        // 来源侧落点：可映射则映射，否则落到当前导入笔记/块
        Long noteId = ctx.resolve(ctx.getNoteIds(), token.getPayloadValue(P_NOTE));
        r.noteId = noteId != null ? noteId : currentNoteId;
        Long blockId = ctx.resolve(ctx.getBlockIds(), token.getPayloadValue(P_BLOCK));
        r.blockId = blockId != null ? blockId : currentBlockId;
        return r;
    }

    /**
     * 重建 NoteNotelink 行：映射命中的 link id 直接按新 id 更新；原 id 空闲时按原 id
     * 恢复插入（行 id 保留，正文锚点 data-link-id 不断链）；原行仍存在或无原 id 时
     * 新 id 插入（新 id 由调用方回写锚点）。
     *
     * @return 最终行 id（回写 data-link-id）
     */
    private Long rebuildSemanticRow(NoteInlineToken token, NoteInlineTokenMapping ctx, SemanticResolution r) {
        NoteNotelink row = new NoteNotelink();
        row.setContextText(token.getReadableText());
        row.setNoteId(r.noteId);
        row.setBlockId(r.blockId);
        row.setLinkDwTableId(r.tableId);
        row.setLinkRecordId(r.recordId);
        row.setLinkColumnId(r.columnId);
        row.setLinkItemId(r.itemId);
        row.setLinkNoteId(r.linkNoteId);
        row.setItemValue(r.itemValue);

        String origLink = token.getPayloadValue(P_LINK);
        Long mappedLink = ctx.resolve(ctx.getLinkIds(), origLink);
        if (mappedLink != null) {
            row.setId(mappedLink);
            noteNotelinkMapper.updateNoteNotelinkCoordinates(row);
            return mappedLink;
        }
        if (origLink != null && !origLink.isEmpty()) {
            try {
                Long origId = Long.parseLong(origLink);
                if (noteNotelinkMapper.selectNoteNotelinkById(origId) == null) {
                    row.setId(origId);
                    noteNotelinkMapper.updateNoteNotelinkCoordinates(row);
                    return origId;
                }
            } catch (NumberFormatException e) {
                log.warn("[INLINE-TOKEN] rebuild: invalid link id, insert new row, link={}", origLink);
            }
        }
        noteNotelinkMapper.insertNoteNotelink(row);
        return row.getId();
    }

    /** 语义锚点元素 HTML（属性镜像前端 setAnchorAttributes；词级文本按惯例带中括号） */
    private String buildSemanticAnchorHtml(SemanticResolution r, NoteInlineToken token, Long finalId) {
        Document doc = Jsoup.parse("");
        doc.outputSettings().prettyPrint(false);
        Element anchor = doc.createElement("a");
        anchor.attr("data-type", "semantic");
        anchor.attr("data-link-id", String.valueOf(finalId));
        if (r.noteId != null) {
            anchor.attr("data-source-id", String.valueOf(r.noteId));
        }
        if (r.blockId != null) {
            anchor.attr("data-block-id", String.valueOf(r.blockId));
        }
        anchor.attr("data-table-id", String.valueOf(r.tableId));
        anchor.attr("data-record-id", String.valueOf(r.recordId));
        if (r.columnId != null) {
            anchor.attr("data-column-id", String.valueOf(r.columnId));
        }
        if (r.linkNoteId != null) {
            anchor.attr("data-owner-note-id", String.valueOf(r.linkNoteId));
        }
        anchor.text("[" + token.getReadableText() + "]");
        doc.body().appendChild(anchor);
        return anchor.outerHtml();
    }

    /** 页面导航锚点元素 HTML（自包含：id + title） */
    private String buildPageAnchorHtml(String id, String title) {
        Document doc = Jsoup.parse("");
        doc.outputSettings().prettyPrint(false);
        Element pageAnchor = doc.createElement("c");
        pageAnchor.attr("id", id);
        pageAnchor.text(title);
        doc.body().appendChild(pageAnchor);
        return pageAnchor.outerHtml();
    }

    /** 双轨解析的中间结果（failure 非空 = 降级） */
    private static class SemanticResolution {
        Long tableId;
        Long recordId;
        Long columnId;
        Long itemId;
        String itemValue;
        Long linkNoteId;
        Long noteId;
        Long blockId;
        boolean relocated;
        String relocationDetail;
        String failure;
    }

    // ============ 编解码工具（语法冻结，serialize/parse 共用） ============

    /** strip 可读文本首尾的 [ ]（与 restoreAnchors 的 R8 规则一致） */
    private String stripBracket(String text) {
        if (text == null) {
            return null;
        }
        return text.replaceAll("^\\[|\\]$", "");
    }

    /** 可读文本转义：\ → \\，] → \]，) → \)，[ → \[ */
    private String escapeReadable(String text) {
        if (text == null) {
            return null;
        }
        return text.replace("\\", "\\\\")
                .replace("]", "\\]")
                .replace(")", "\\)")
                .replace("[", "\\[");
    }

    /** 可读文本反转义（escapeReadable 的逆） */
    private String unescapeReadable(String text) {
        if (text == null) {
            return null;
        }
        StringBuilder sb = new StringBuilder(text.length());
        for (int i = 0; i < text.length(); i++) {
            char c = text.charAt(i);
            if (c == '\\' && i + 1 < text.length()) {
                char next = text.charAt(i + 1);
                if (next == '\\' || next == ']' || next == ')' || next == '[') {
                    sb.append(next);
                    i++;
                    continue;
                }
            }
            sb.append(c);
        }
        return sb.toString();
    }

    /** RFC 3986 percent-encode（空格 → %20 而非 +） */
    private String percentEncode(String value) {
        if (value == null) {
            return null;
        }
        try {
            return URLEncoder.encode(value, "UTF-8").replace("+", "%20");
        } catch (UnsupportedEncodingException e) {
            throw new IllegalStateException("UTF-8 encoding unsupported", e);
        }
    }

    /** RFC 3986 percent-decode；失败返回 null（畸形标记） */
    private String percentDecode(String value) {
        try {
            return URLDecoder.decode(value, "UTF-8");
        } catch (UnsupportedEncodingException | IllegalArgumentException e) {
            return null;
        }
    }

    /** 令牌 → URI 文本形态：[可读文本](rainote://type?query) */
    private String tokenToText(NoteInlineToken token) {
        StringBuilder sb = new StringBuilder();
        sb.append('[').append(escapeReadable(token.getReadableText())).append(']');
        sb.append('(').append(TOKEN_SCHEME).append(token.getTokenType()).append('?');
        boolean first = true;
        for (Map.Entry<String, String> entry : token.getPayload().entrySet()) {
            if (!first) {
                sb.append('&');
            }
            first = false;
            sb.append(percentEncode(entry.getKey())).append('=')
                    .append(percentEncode(entry.getValue()));
        }
        sb.append(')');
        return sb.toString();
    }
}
