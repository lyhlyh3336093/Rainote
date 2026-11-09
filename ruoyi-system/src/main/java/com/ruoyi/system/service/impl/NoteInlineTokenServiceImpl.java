package com.ruoyi.system.service.impl;

import com.ruoyi.system.domain.NoteDwtable;
import com.ruoyi.system.domain.vo.NoteRecordVo;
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
import org.springframework.stereotype.Service;

import java.net.URLDecoder;
import java.net.URLEncoder;
import java.io.UnsupportedEncodingException;
import java.util.ArrayList;
import java.util.Collections;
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

    private final NoteDwtableMapper noteDwtableMapper;
    private final NoteNoteMapper noteNoteMapper;
    private final NoteRecordMapper noteRecordMapper;
    private final NoteNotelinkMapper noteNotelinkMapper;
    private final NoteDwtableItemMapper noteDwtableItemMapper;

    public NoteInlineTokenServiceImpl(NoteDwtableMapper noteDwtableMapper,
                                      NoteNoteMapper noteNoteMapper,
                                      NoteRecordMapper noteRecordMapper,
                                      NoteNotelinkMapper noteNotelinkMapper,
                                      NoteDwtableItemMapper noteDwtableItemMapper) {
        this.noteDwtableMapper = noteDwtableMapper;
        this.noteNoteMapper = noteNoteMapper;
        this.noteRecordMapper = noteRecordMapper;
        this.noteNotelinkMapper = noteNotelinkMapper;
        this.noteDwtableItemMapper = noteDwtableItemMapper;
    }

    // ============ serialize（导出侧） ============

    @Override
    public String serialize(String blockHtml) {
        if (blockHtml == null || blockHtml.isEmpty()) {
            return blockHtml;
        }
        // 快速过滤：不含任何锚点/令牌标记的字符串直接跳过，避免 Jsoup round-trip 损坏
        if (!blockHtml.contains(SEMANTIC_MARKER) && !blockHtml.contains(PAGE_ANCHOR_MARKER)
                && !blockHtml.contains(URI_TOKEN_MARKER)) {
            return blockHtml;
        }
        Document doc = Jsoup.parse(blockHtml);
        doc.outputSettings().prettyPrint(false);
        boolean changed = false;

        // 字面逃逸写入：正文中未逃逸的 rainote:// 先补反斜杠前缀（在锚点替换前执行，
        // 避免误伤本服务产出的令牌文本——往返后 parse/rebuild 侧据此跳过字面出现）
        escapeLiteralTokenScheme(doc);

        // run 级缓存：同一目标的可读标识解析只落库一次（对齐导出侧 noteTitleCache 惯例）
        Map<Long, String> tableTitleCache = new LinkedHashMap<>();
        Map<Long, String> recordNameCache = new LinkedHashMap<>();

        for (Element anchor : doc.select(SEMANTIC_ANCHOR_SELECTOR)) {
            NoteInlineToken token = semanticTokenFromAnchor(anchor);
            if (token != null) {
                resolveReadableTarget(token, tableTitleCache, recordNameCache);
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
     * 字面逃逸写入：遍历文本节点，为未逃逸的 rainote:// 补反斜杠前缀。
     * 已逃逸（前缀反斜杠且非转义反斜杠自身）的出现保持不变，避免双重逃逸。
     */
    private void escapeLiteralTokenScheme(Document doc) {
        for (Element el : doc.body().getAllElements()) {
            for (TextNode tn : new ArrayList<>(el.textNodes())) {
                String text = tn.text();
                if (!text.contains(TOKEN_SCHEME)) {
                    continue;
                }
                String escaped = escapeUnescapedScheme(text);
                if (!escaped.equals(text)) {
                    tn.replaceWith(new TextNode(escaped));
                }
            }
        }
    }

    /** 为文本中未逃逸的 rainote:// 补反斜杠前缀 */
    private String escapeUnescapedScheme(String text) {
        StringBuilder sb = new StringBuilder(text.length() + 16);
        int prev = 0;
        int i = 0;
        while ((i = text.indexOf(TOKEN_SCHEME, i)) >= 0) {
            boolean alreadyEscaped = i > 0 && text.charAt(i - 1) == '\\'
                    && !isEscapedBackslash(text, i - 1);
            if (alreadyEscaped) {
                i += TOKEN_SCHEME.length();
                continue;
            }
            sb.append(text, prev, i).append('\\');
            prev = i;
            i += TOKEN_SCHEME.length();
        }
        if (prev == 0) {
            return text;
        }
        sb.append(text, prev, text.length());
        return sb.toString();
    }

    /**
     * 从语义锚点元素构建令牌（纯函数，无 DB 访问）。
     * 载荷映射：link←data-link-id、note←data-source-id、block←data-block-id、
     * table←data-table-id、record←data-record-id、column←data-column-id（空属性省略）。
     * item 不入令牌（重建时由目标表 NoteDwtableItem 派生）。
     * t/n 可读标识仅 serialize 路径经 {@link #resolveReadableTarget} 富化——
     * parse/rebuild HTML 入口不消费 t/n，不做无差别落库。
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
     * 解析目标侧可读标识：t=目标表归属笔记名、n=记录显示名（仅 serialize 路径调用）。
     * run 级缓存去重：同一表/记录多次出现只落库一次（对齐导出侧 noteTitleCache 惯例）。
     * 悬空引用（表/笔记/记录已不存在）时省略对应参数——导入侧按降级语义处理。
     */
    private void resolveReadableTarget(NoteInlineToken token,
                                       Map<Long, String> tableTitleCache,
                                       Map<Long, String> recordNameCache) {
        String tableId = token.getPayloadValue(P_TABLE);
        if (tableId == null || tableId.isEmpty()) {
            return;
        }
        try {
            long tableIdVal = Long.parseLong(tableId);
            String title = tableTitleCache.get(tableIdVal);
            if (title == null) {
                NoteDwtable table = noteDwtableMapper.selectNoteDwtableById(tableIdVal);
                if (table != null && table.getNoteId() != null) {
                    NoteNote note = noteNoteMapper.selectNoteNoteById(table.getNoteId());
                    title = note != null ? note.getTitle() : null;
                }
                tableTitleCache.put(tableIdVal, title != null ? title : "");
            }
            if (title != null && !title.isEmpty()) {
                token.putPayload(P_TARGET_NOTE_NAME, title);
            }
        } catch (NumberFormatException e) {
            log.warn("[INLINE-TOKEN] serialize: invalid table id, omit t/n, tableId={}", tableId);
            return;
        }
        String recordId = token.getPayloadValue(P_RECORD);
        if (recordId != null && !recordId.isEmpty()) {
            try {
                long recordIdVal = Long.parseLong(recordId);
                String name = recordNameCache.get(recordIdVal);
                if (name == null) {
                    NoteRecord record = noteRecordMapper.selectNoteRecordById(recordIdVal);
                    name = record != null ? record.getName() : "";
                    recordNameCache.put(recordIdVal, name);
                }
                if (!name.isEmpty()) {
                    token.putPayload(P_RECORD_NAME, name);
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
        for (UriTokenMatch match : scanUriTokens(rawText)) {
            if (match.literalEscaped) {
                continue;
            }
            NoteInlineToken token = new NoteInlineToken(match.type, new LinkedHashMap<>(), match.readable);
            if (!parseQuery(token, match.query)) {
                // 畸形 query：载荷置空，type 保留原文，交由 rebuild 降级+报告
                token.setPayload(new LinkedHashMap<>());
            }
            tokens.add(token);
        }
    }

    /**
     * 共享令牌扫描（parse 与 rebuild 双路径唯一入口）：
     * 实体反转义 → 正则扫描 → 字面逃逸判定 → 载荷预解析。
     */
    private List<UriTokenMatch> scanUriTokens(String rawText) {
        String text = org.jsoup.parser.Parser.unescapeEntities(rawText, false);
        Matcher matcher = URI_TOKEN_PATTERN.matcher(text);
        List<UriTokenMatch> matches = new ArrayList<>();
        while (matcher.find()) {
            UriTokenMatch match = new UriTokenMatch();
            match.tokenText = matcher.group(0);
            match.readable = unescapeReadable(matcher.group(1));
            match.type = matcher.group(2);
            match.query = matcher.group(3);
            match.start = matcher.start();
            match.end = matcher.end();
            match.literalEscaped = match.start > 0
                    && text.charAt(match.start - 1) == '\\'
                    && !isEscapedBackslash(text, match.start - 1);
            matches.add(match);
        }
        return matches;
    }

    /** URI 令牌扫描的中间结果（parse 与 rebuild 共用） */
    private static class UriTokenMatch {
        String tokenText;
        String readable;
        String type;
        String query;
        int start;
        int end;
        boolean literalEscaped;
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

        // run 级解析缓存：令牌间共享同目标解析结果（对齐导出侧缓存惯例，避免逐令牌重复落库）
        Map<Long, Long> tableNoteIdCache = new LinkedHashMap<>();
        Map<String, NoteDwtableItem> itemCache = new LinkedHashMap<>();
        Map<String, SemanticResolution> fallbackCache = new LinkedHashMap<>();

        // 入口一：HTML 锚点（含存量形态）——Jsoup 层原地改写或降级
        if (text.contains(SEMANTIC_MARKER) || text.contains(PAGE_ANCHOR_MARKER)) {
            text = rebuildHtmlAnchors(text, currentNoteId, currentBlockId, ctx,
                    tableNoteIdCache, itemCache, fallbackCache, new HashSet<>(), reports);
        }
        // 入口二：URI 令牌——字符串层替换（成功还原为锚点元素，失败降级为纯文本）
        if (text.contains(URI_TOKEN_MARKER)) {
            text = rebuildUriTokens(text, currentNoteId, currentBlockId, ctx,
                    tableNoteIdCache, itemCache, fallbackCache, new HashSet<>(), reports);
        }
        return new NoteInlineTokenRebuildResult(text, reports);
    }

    @Override
    public NoteInlineTokenRebuildResult rebuild(String text, Long currentNoteId, Long currentBlockId,
                                                NoteInlineTokenMapping mapping, Set<String> seenPageAnchorIds) {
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

        Map<Long, Long> tableNoteIdCache = new LinkedHashMap<>();
        Map<String, NoteDwtableItem> itemCache = new LinkedHashMap<>();
        Map<String, SemanticResolution> fallbackCache = new LinkedHashMap<>();
        Set<String> pageAnchorIds = seenPageAnchorIds != null ? seenPageAnchorIds : new HashSet<>();

        if (text.contains(SEMANTIC_MARKER) || text.contains(PAGE_ANCHOR_MARKER)) {
            text = rebuildHtmlAnchors(text, currentNoteId, currentBlockId, ctx,
                    tableNoteIdCache, itemCache, fallbackCache, pageAnchorIds, reports);
        }
        if (text.contains(URI_TOKEN_MARKER)) {
            text = rebuildUriTokens(text, currentNoteId, currentBlockId, ctx,
                    tableNoteIdCache, itemCache, fallbackCache, pageAnchorIds, reports);
        }
        return new NoteInlineTokenRebuildResult(text, reports);
    }

    /** HTML 入口重建：语义锚点原地更新属性/降级，页面导航锚点做 id 冲突与空 id 检查 */
    private String rebuildHtmlAnchors(String text, Long currentNoteId, Long currentBlockId,
                                      NoteInlineTokenMapping ctx,
                                      Map<Long, Long> tableNoteIdCache,
                                      Map<String, NoteDwtableItem> itemCache,
                                      Map<String, SemanticResolution> fallbackCache,
                                      Set<String> seenPageAnchorIds,
                                      List<NoteInlineTokenReportEntry> reports) {
        Document doc = Jsoup.parse(text);
        doc.outputSettings().prettyPrint(false);
        for (Element anchor : doc.select(SEMANTIC_ANCHOR_SELECTOR)) {
            NoteInlineToken token = semanticTokenFromAnchor(anchor);
            SemanticResolution r = resolveSemantic(token, ctx, currentNoteId, currentBlockId,
                    tableNoteIdCache, itemCache, fallbackCache);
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
            } else {
                anchor.removeAttr("data-owner-note-id");
            }
            if (r.noteId != null) {
                anchor.attr("data-source-id", String.valueOf(r.noteId));
            } else {
                anchor.removeAttr("data-source-id");
            }
            if (r.blockId != null) {
                anchor.attr("data-block-id", String.valueOf(r.blockId));
            } else {
                anchor.removeAttr("data-block-id");
            }
            addSemanticResolutionReport(reports, currentBlockId, token.getSourceHtml(), r);
        }
        // 页面导航锚点：空 id 与同页 id 冲突检测，降级为纯文本（报告为全量处置清单）
        for (Element pageAnchor : doc.select(PAGE_ANCHOR_SELECTOR)) {
            String id = pageAnchor.id();
            if (id == null || id.isEmpty()) {
                pageAnchor.replaceWith(new TextNode(pageAnchor.text()));
                reports.add(new NoteInlineTokenReportEntry(currentBlockId, pageAnchor.outerHtml(),
                        "页内锚点缺 id", NoteInlineTokenReportEntry.ACTION_DEGRADED));
            } else if (!seenPageAnchorIds.add(id)) {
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

    /**
     * URI 入口重建：逐枚令牌替换为锚点元素 HTML 或降级纯文本。
     * 实体安全：令牌检测在反转义文本上进行，但输出时非令牌字面段重新转义
     * &amp;/&lt;/&gt;——避免把被转义的用户文本（如 &amp;lt;script&amp;gt;）还原为活标记。
     */
    private String rebuildUriTokens(String text, Long currentNoteId, Long currentBlockId,
                                    NoteInlineTokenMapping ctx,
                                    Map<Long, Long> tableNoteIdCache,
                                    Map<String, NoteDwtableItem> itemCache,
                                    Map<String, SemanticResolution> fallbackCache,
                                    Set<String> seenPageAnchorIds,
                                    List<NoteInlineTokenReportEntry> reports) {
        String unescaped = org.jsoup.parser.Parser.unescapeEntities(text, false);
        StringBuilder sb = new StringBuilder();
        int lastEnd = 0;
        for (UriTokenMatch match : scanUriTokens(text)) {
            if (match.literalEscaped) {
                // 字面逃逸：保留原文（含反斜杠，由调用方决定是否还原显示）
                continue;
            }
            int start = match.start;
            String readable = match.readable;
            String type = match.type;
            String tokenText = match.tokenText;
            NoteInlineToken token = new NoteInlineToken(type, new LinkedHashMap<>(), readable);
            boolean wellFormed = parseQuery(token, match.query);
            String replacement;
            if (!wellFormed) {
                replacement = readable;
                reports.add(new NoteInlineTokenReportEntry(currentBlockId, tokenText,
                        "令牌载荷畸形", NoteInlineTokenReportEntry.ACTION_DEGRADED));
            } else if (NoteInlineToken.TYPE_SEMANTIC.equals(type)) {
                SemanticResolution r = resolveSemantic(token, ctx, currentNoteId, currentBlockId,
                        tableNoteIdCache, itemCache, fallbackCache);
                if (r.failure != null) {
                    replacement = readable;
                    reports.add(new NoteInlineTokenReportEntry(currentBlockId, tokenText,
                            r.failure, NoteInlineTokenReportEntry.ACTION_DEGRADED));
                } else {
                    Long finalId = rebuildSemanticRow(token, ctx, r);
                    replacement = buildSemanticAnchorHtml(r, token, finalId);
                    addSemanticResolutionReport(reports, currentBlockId, tokenText, r);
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
            sb.append(escapeHtmlEntities(unescaped.substring(lastEnd, start))).append(replacement);
            lastEnd = match.end;
        }
        sb.append(escapeHtmlEntities(unescaped.substring(lastEnd)));
        return sb.toString();
    }

    /** 字面段实体转义（幂等：已转义的 &amp; 还原后再次转义回到原形） */
    private String escapeHtmlEntities(String text) {
        return text.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;");
    }

    /** 语义引用重建的处置报告条目（两入口共用，避免审计文案分叉） */
    private void addSemanticResolutionReport(List<NoteInlineTokenReportEntry> reports,
                                             Long blockId, String tokenText, SemanticResolution r) {
        String reason = r.relocated
                ? "名称回退重定位: " + r.relocationDetail + (r.columnId == null ? "；列/单元格未重连" : "")
                : "ID 映射精确重建";
        reports.add(new NoteInlineTokenReportEntry(blockId, tokenText, reason,
                r.relocated ? NoteInlineTokenReportEntry.ACTION_RELOCATED
                        : NoteInlineTokenReportEntry.ACTION_RESTORED));
    }

    /**
     * 双轨目标解析：ID 映射精确命中 → 名称回退（t+n 匹配键）。
     * <p>
     * 名称回退容错基线（与 10-09 表格侧统一）：精确匹配 → 去空格 → 唯一前缀。
     * Mapper 的 title/name 查询为 LIKE 子串语义，故在应用层做容错过滤——
     * 只在过滤后的候选中判唯一/歧义，杜绝"子串命中即重定位"。
     * t 与 n 均必填：任一缺失即降级，杜绝缺 n 时退化为"全表唯一记录即命中"。
     * 失败时 resolution.failure 非空（降级原因）。
     */
    private SemanticResolution resolveSemantic(NoteInlineToken token, NoteInlineTokenMapping ctx,
                                               Long currentNoteId, Long currentBlockId,
                                               Map<Long, Long> tableNoteIdCache,
                                               Map<String, NoteDwtableItem> itemCache,
                                               Map<String, SemanticResolution> fallbackCache) {
        SemanticResolution r = new SemanticResolution();
        Long tableId = resolveIdOrPassThrough(ctx.getTableIds(), token.getPayloadValue(P_TABLE));
        Long recordId = resolveIdOrPassThrough(ctx.getRecordIds(), token.getPayloadValue(P_RECORD));
        Long columnId = resolveIdOrPassThrough(ctx.getColumnIds(), token.getPayloadValue(P_COLUMN));
        if (tableId != null && recordId != null) {
            r.tableId = tableId;
            r.recordId = recordId;
            r.columnId = columnId;
        } else {
            // 名称回退：t（目标表归属笔记名）+ n（记录显示名），匹配键恒为 t+n 组合
            String t = token.getPayloadValue(P_TARGET_NOTE_NAME);
            String n = token.getPayloadValue(P_RECORD_NAME);
            if (t == null || t.isEmpty() || n == null || n.isEmpty()) {
                r.failure = (t == null || t.isEmpty())
                        ? "ID 不可解析且令牌无目标侧可读标识"
                        : "ID 不可解析且令牌缺记录名（n）";
                return r;
            }
            String fallbackKey = t + "\u0000" + n;
            SemanticResolution cached = fallbackCache.get(fallbackKey);
            if (cached != null) {
                if (cached.failure != null) {
                    r.failure = cached.failure;
                    return r;
                }
                r.tableId = cached.tableId;
                r.recordId = cached.recordId;
                r.columnId = null; // 跨实例回退解析不出列——显式降级（linkColumnId/linkItemId 为空）
                r.relocated = true;
                r.relocationDetail = cached.relocationDetail;
            } else {
                resolveByNameFallback(t, n, r);
                fallbackCache.put(fallbackKey, r);
                if (r.failure != null) {
                    return r;
                }
            }
        }
        // linkNoteId 派生：目标数据表归属笔记（不入令牌载荷），run 级缓存去重
        r.linkNoteId = resolveTableNoteId(r.tableId, tableNoteIdCache);
        // linkItemId 派生：同实例路径经 NoteDwtableItem 按 (columnId, recordId) 查询；
        // 跨实例回退解析不出列时保持为空（RELOCATED 条目注明列/单元格未重连）
        if (r.columnId != null) {
            String itemKey = r.tableId + ":" + r.recordId + ":" + r.columnId;
            NoteDwtableItem item = itemCache.get(itemKey);
            if (item == null) {
                NoteDwtableItem cond = new NoteDwtableItem();
                cond.setDwtId(r.tableId);
                cond.setRecordId(r.recordId);
                cond.setColumnId(r.columnId);
                item = noteDwtableItemMapper.selectNoteDwtableItemByRecordAndColumn(cond);
                itemCache.put(itemKey, item);
            }
            if (item != null) {
                r.itemId = item.getId();
                r.itemValue = item.getValue();
            }
        }
        // 来源侧落点：可映射则映射（含新 id 直通），否则落到当前导入笔记/块
        Long noteId = resolveIdOrPassThrough(ctx.getNoteIds(), token.getPayloadValue(P_NOTE));
        r.noteId = noteId != null ? noteId : currentNoteId;
        Long blockId = resolveIdOrPassThrough(ctx.getBlockIds(), token.getPayloadValue(P_BLOCK));
        r.blockId = blockId != null ? blockId : currentBlockId;
        return r;
    }

    /**
     * 映射解析 + 新 id 直通：id 命中映射键返回新 id；id 已是映射值（先前重建的产物，
     * 即幂等二次进入）原样通过；既非键也非值视为不可解析返回 null。
     */
    private Long resolveIdOrPassThrough(Map<Long, Long> map, String id) {
        Long mapped = NoteInlineTokenMapping.resolve(map, id);
        if (mapped != null) {
            return mapped;
        }
        if (id == null || id.isEmpty() || map.isEmpty()) {
            return null;
        }
        try {
            Long val = Long.parseLong(id);
            return map.containsValue(val) ? val : null;
        } catch (NumberFormatException e) {
            return null;
        }
    }

    /** 名称回退链（t → 笔记 → 表 → n → 记录），应用层容错过滤后判唯一/歧义 */
    private void resolveByNameFallback(String t, String n, SemanticResolution r) {
        NoteNote noteQuery = new NoteNote();
        noteQuery.setTitle(t);
        List<NoteNote> likeNotes = noteNoteMapper.selectNoteNoteList(noteQuery);
        List<NoteNote> notes = filterTolerant(likeNotes,
                candidate -> candidate.getTitle(), t);
        if (notes.isEmpty()) {
            r.failure = "目标笔记不存在: " + t;
            return;
        }
        if (notes.size() > 1) {
            r.failure = "目标笔记名歧义: " + t;
            return;
        }
        NoteDwtable tableQuery = new NoteDwtable();
        tableQuery.setNoteId(notes.get(0).getId());
        List<NoteDwtable> tables = noteDwtableMapper.selectNoteDwtableList(tableQuery);
        if (tables == null || tables.isEmpty()) {
            r.failure = "目标笔记下无数据表: " + t;
            return;
        }
        if (tables.size() > 1) {
            r.failure = "目标表歧义（归属笔记下多表）: " + t;
            return;
        }
        Long resolvedTableId = tables.get(0).getId();
        NoteRecordVo recordQuery = new NoteRecordVo();
        recordQuery.setName(n);
        recordQuery.setDwtableId(resolvedTableId);
        List<NoteRecord> likeRecords = noteRecordMapper.selectNoteRecordList(recordQuery);
        List<NoteRecord> records = filterTolerant(likeRecords,
                candidate -> candidate.getName(), n);
        if (records.isEmpty()) {
            r.failure = "目标记录不存在: " + n;
            return;
        }
        if (records.size() > 1) {
            r.failure = "记录名歧义: " + n;
            return;
        }
        r.tableId = resolvedTableId;
        r.recordId = records.get(0).getId();
        r.columnId = null; // 跨实例回退解析不出列——显式降级（linkColumnId/linkItemId 为空）
        r.relocated = true;
        r.relocationDetail = "t=" + t + ", n=" + n;
    }

    /**
     * 容错匹配过滤（Mapper 查询为 LIKE 子串语义，须在应用层收口）：
     * 精确全等 → 去空格全等 → 唯一前缀。
     * 任一层命中即返回该层候选（含空列表=该层无命中，进入下一层）；
     * 全部层级无命中返回空列表；唯一前缀有多命中时返回全部（由调用方判歧义）。
     */
    private <T> List<T> filterTolerant(List<T> candidates, java.util.function.Function<T, String> nameGetter,
                                       String target) {
        if (candidates == null || candidates.isEmpty()) {
            return Collections.emptyList();
        }
        List<T> exact = new ArrayList<>();
        for (T candidate : candidates) {
            String name = nameGetter.apply(candidate);
            if (name != null && name.equals(target)) {
                exact.add(candidate);
            }
        }
        if (!exact.isEmpty()) {
            return exact;
        }
        String trimmed = target.trim();
        if (!trimmed.equals(target)) {
            List<T> trimmedMatches = new ArrayList<>();
            for (T candidate : candidates) {
                String name = nameGetter.apply(candidate);
                if (name != null && name.trim().equals(trimmed)) {
                    trimmedMatches.add(candidate);
                }
            }
            if (!trimmedMatches.isEmpty()) {
                return trimmedMatches;
            }
        }
        // 唯一前缀：所有以 target 为前缀的候选；多个时整体返回，由调用方判歧义
        List<T> prefixMatches = new ArrayList<>();
        for (T candidate : candidates) {
            String name = nameGetter.apply(candidate);
            if (name != null && name.startsWith(target)) {
                prefixMatches.add(candidate);
            }
        }
        return prefixMatches.size() == 1 ? prefixMatches : new ArrayList<>();
    }

    /** 目标表归属笔记 id（linkNoteId），run 级缓存去重 */
    private Long resolveTableNoteId(Long tableId, Map<Long, Long> cache) {
        if (tableId == null) {
            return null;
        }
        Long noteId = cache.get(tableId);
        if (noteId == null) {
            NoteDwtable table = noteDwtableMapper.selectNoteDwtableById(tableId);
            noteId = table != null ? table.getNoteId() : null;
            cache.put(tableId, noteId);
        }
        return noteId;
    }

    /**
     * 重建 NoteNotelink 行：映射命中的 link id 直接按新 id 更新；原 id 空闲时按原 id
     * 恢复插入（行 id 保留，正文锚点 data-link-id 不断链）；原 id 已被占用时做归属校验——
     * 占用行属于同一来源笔记（同一条逻辑链接的先前重建）则按原 id 幂等 upsert，
     * 否则新 id 插入（避免覆写他人行，新 id 由调用方回写锚点）。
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
                NoteNotelink existing = noteNotelinkMapper.selectNoteNotelinkById(origId);
                if (existing == null) {
                    row.setId(origId);
                    noteNotelinkMapper.updateNoteNotelinkCoordinates(row);
                    return origId;
                }
                // 归属校验（幂等）：占用行属于同一来源笔记 → 同一逻辑链接的先前重建，按原 id upsert
                if (r.noteId != null && r.noteId.equals(existing.getNoteId())) {
                    row.setId(origId);
                    noteNotelinkMapper.updateNoteNotelinkCoordinates(row);
                    return origId;
                }
                log.warn("[INLINE-TOKEN] rebuild: link id {} occupied by another note's row, inserting new row", origId);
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
