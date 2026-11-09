package com.ruoyi.system.service.impl;

import com.ruoyi.common.exception.ServiceException;
import com.ruoyi.system.domain.NoteDwtable;
import com.ruoyi.system.domain.NoteDwtableItem;
import com.ruoyi.system.domain.NoteInlineTokenMapping;
import com.ruoyi.system.domain.NoteInlineTokenReportEntry;
import com.ruoyi.system.domain.NoteInlineTokenRebuildResult;
import com.ruoyi.system.domain.NoteNotelink;
import com.ruoyi.system.domain.NoteNote;
import com.ruoyi.system.domain.NoteRecord;
import com.ruoyi.system.mapper.NoteDwtableItemMapper;
import com.ruoyi.system.mapper.NoteDwtableMapper;
import com.ruoyi.system.mapper.NoteNoteMapper;
import com.ruoyi.system.mapper.NoteNotelinkMapper;
import com.ruoyi.system.mapper.NoteRecordMapper;
import com.ruoyi.system.service.BackupLockUtil;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.mockito.junit.jupiter.MockitoSettings;
import org.mockito.quality.Strictness;

import java.util.Arrays;
import java.util.Collections;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

/**
 * NoteInlineTokenServiceImpl 重建路径测试（U3 双轨解析/入库/降级 + U4 一致性套件）。
 * <p>
 * Mockito 注入 mapper（新服务有 mapper 依赖，不适用零依赖直实例化先例），
 * fixture 文本直调共享服务——服务级一致性验收口径。
 */
@ExtendWith(MockitoExtension.class)
@MockitoSettings(strictness = Strictness.LENIENT)
class NoteInlineTokenRebuildTest {

    @Mock
    private NoteDwtableMapper noteDwtableMapper;

    @Mock
    private NoteNoteMapper noteNoteMapper;

    @Mock
    private NoteRecordMapper noteRecordMapper;

    @Mock
    private NoteNotelinkMapper noteNotelinkMapper;

    @Mock
    private NoteDwtableItemMapper noteDwtableItemMapper;

    @InjectMocks
    private NoteInlineTokenServiceImpl service;

    @BeforeEach
    void setUp() {
        BackupLockUtil.releaseLock();
    }

    @AfterEach
    void tearDown() {
        BackupLockUtil.releaseLock();
    }

    /** 同实例映射：旧 → 新 */
    private NoteInlineTokenMapping sameInstanceMapping() {
        NoteInlineTokenMapping mapping = new NoteInlineTokenMapping();
        mapping.getTableIds().put(3L, 30L);
        mapping.getRecordIds().put(42L, 420L);
        mapping.getColumnIds().put(25L, 250L);
        mapping.getNoteIds().put(7L, 70L);
        mapping.getBlockIds().put(88L, 880L);
        return mapping;
    }

    private void stubIdPathResolution(long itemId) {
        NoteDwtableItem item = new NoteDwtableItem();
        item.setId(itemId);
        item.setValue("满攻");
        when(noteDwtableItemMapper.selectNoteDwtableItemByRecordAndColumn(any())).thenReturn(item);
        NoteDwtable table = new NoteDwtable();
        table.setId(30L);
        table.setNoteId(2L);
        when(noteDwtableMapper.selectNoteDwtableById(30L)).thenReturn(table);
    }

    // ============ AE1（URI 入口）：同实例 ID 映射精确重建，原行 id 保留 ============

    @Test
    void testRebuild_uriToken_sameInstance_rowIdPreservedAndAnchorRestored() {
        stubIdPathResolution(9000L);
        when(noteNotelinkMapper.selectNoteNotelinkById(100L)).thenReturn(null);

        String tokenText = "[红门](rainote://semantic?link=100&note=7&block=88&table=3&record=42&column=25)";
        NoteInlineTokenRebuildResult result =
                service.rebuild(tokenText, 70L, 880L, sameInstanceMapping());

        // 正文还原为锚点元素：新坐标 + 原行 id 回写
        String text = result.getRebuiltText();
        assertTrue(text.contains("data-link-id=\"100\""), "原行 id 保留并回写 data-link-id: " + text);
        assertTrue(text.contains("data-table-id=\"30\""), "目标表映射到新 id");
        assertTrue(text.contains("data-record-id=\"420\""), "目标记录映射到新 id");
        assertTrue(text.contains("data-column-id=\"250\""), "目标列映射到新 id");
        assertTrue(text.contains("data-owner-note-id=\"2\""), "linkNoteId 由目标表归属派生");
        assertTrue(text.contains("[红门]"), "锚点词级文本带中括号还原");

        // NoteNotelink 行：原 id 恢复插入 + linkItemId 派生 + 来源侧落点
        ArgumentCaptor<NoteNotelink> captor = ArgumentCaptor.forClass(NoteNotelink.class);
        verify(noteNotelinkMapper).updateNoteNotelinkCoordinates(captor.capture());
        NoteNotelink row = captor.getValue();
        assertEquals(100L, row.getId());
        assertEquals(9000L, row.getLinkItemId(), "linkItemId 由 NoteDwtableItem 派生");
        assertEquals("满攻", row.getItemValue());
        assertEquals(2L, row.getLinkNoteId());
        assertEquals(70L, row.getNoteId());
        assertEquals(880L, row.getBlockId());
        assertEquals("红门", row.getContextText());
        verify(noteNotelinkMapper, never()).insertNoteNotelink(any());

        // 报告：RESTORED
        assertEquals(1, result.getReports().size());
        assertEquals(NoteInlineTokenReportEntry.ACTION_RESTORED, result.getReports().get(0).getAction());
    }

    // ============ AE1（HTML 锚点入口）：raw HTML 直接 parse→rebuild ============

    @Test
    void testRebuild_htmlAnchorEntry_rowRebuiltAndAttrsUpdated() {
        stubIdPathResolution(9000L);
        // 原行仍存在 → 新 id 插入（不承诺行 id 不变）
        when(noteNotelinkMapper.selectNoteNotelinkById(100L)).thenReturn(new NoteNotelink());
        doAnswer(inv -> {
            NoteNotelink row = inv.getArgument(0);
            row.setId(555L);
            return 1;
        }).when(noteNotelinkMapper).insertNoteNotelink(any());

        String html = "前缀<a data-type=\"semantic\" data-link-id=\"100\" data-source-id=\"7\""
                + " data-block-id=\"88\" data-table-id=\"3\" data-record-id=\"42\""
                + " data-column-id=\"25\">[红门]</a>后缀";
        NoteInlineTokenRebuildResult result =
                service.rebuild(html, 70L, 880L, sameInstanceMapping());

        String text = result.getRebuiltText();
        assertTrue(text.contains("data-link-id=\"555\""), "原行仍存在时以新 id 回写: " + text);
        assertFalse(text.contains("data-link-id=\"100\""));
        assertTrue(text.contains("data-table-id=\"30\""));
        verify(noteNotelinkMapper).insertNoteNotelink(any(NoteNotelink.class));
        verify(noteNotelinkMapper, never()).updateNoteNotelinkCoordinates(any());
        assertEquals(NoteInlineTokenReportEntry.ACTION_RESTORED, result.getReports().get(0).getAction());
    }

    // ============ AE2：跨实例名称回退重连（RELOCATED + 溯源） ============

    @Test
    void testRebuild_crossInstance_nameFallbackRelocated() {
        // 名称回退链：t=笔记X → 唯一笔记 → 唯一表 → n=满攻 → 唯一记录
        NoteNote note = new NoteNote();
        note.setId(2L);
        note.setTitle("笔记X");
        when(noteNoteMapper.selectNoteNoteList(any(NoteNote.class))).thenReturn(Collections.singletonList(note));
        NoteDwtable table = new NoteDwtable();
        table.setId(30L);
        table.setNoteId(2L);
        when(noteDwtableMapper.selectNoteDwtableList(any())).thenReturn(Collections.singletonList(table));
        when(noteDwtableMapper.selectNoteDwtableById(30L)).thenReturn(table);
        NoteRecord record = new NoteRecord();
        record.setId(420L);
        record.setName("满攻");
        when(noteRecordMapper.selectNoteRecordList(any())).thenReturn(Collections.singletonList(record));
        when(noteNotelinkMapper.selectNoteNotelinkById(100L)).thenReturn(null);

        // t=笔记X → %E7%AC%94%E8%AE%B0X；n=满攻 → %E6%BB%A1%E6%94%BB（RFC 3986 percent-encoding）
        String tokenText = "[红门](rainote://semantic?link=100&note=7&block=88&table=3&record=42&column=25"
                + "&t=%E7%AC%94%E8%AE%B0X&n=%E6%BB%A1%E6%94%BB)";
        NoteInlineTokenRebuildResult result = service.rebuild(tokenText, 9L, 990L, new NoteInlineTokenMapping());

        // 重建行：目标侧指向新坐标；列/单元格未重连（显式降级语义）
        ArgumentCaptor<NoteNotelink> captor = ArgumentCaptor.forClass(NoteNotelink.class);
        verify(noteNotelinkMapper).updateNoteNotelinkCoordinates(captor.capture());
        NoteNotelink row = captor.getValue();
        assertEquals(100L, row.getId());
        assertEquals(30L, row.getLinkDwTableId());
        assertEquals(420L, row.getLinkRecordId());
        assertNull(row.getLinkColumnId(), "名称回退解析不出列，linkColumnId 为空");
        assertNull(row.getLinkItemId(), "名称回退解析不出单元格，linkItemId 为空");
        assertEquals(2L, row.getLinkNoteId());
        assertEquals(9L, row.getNoteId(), "来源侧不可映射时落到当前导入笔记");

        // 报告：RELOCATED 溯源条目（含 t/n 匹配键），注明列/单元格未重连
        assertEquals(1, result.getReports().size());
        NoteInlineTokenReportEntry report = result.getReports().get(0);
        assertEquals(NoteInlineTokenReportEntry.ACTION_RELOCATED, report.getAction());
        assertTrue(report.getReason().contains("笔记X") && report.getReason().contains("满攻"),
                "溯源条目含匹配键: " + report.getReason());
        assertTrue(report.getReason().contains("未重连") || report.getReason().contains("名称回退"),
                "条目注明重定位语义: " + report.getReason());
    }

    // ============ AE4：名称歧义 → 降级 DEGRADED，主体不受影响 ============

    @Test
    void testRebuild_nameAmbiguity_degradesWithoutBlocking() {
        NoteNote n1 = new NoteNote();
        n1.setId(2L);
        n1.setTitle("笔记X");
        NoteNote n2 = new NoteNote();
        n2.setId(3L);
        n2.setTitle("笔记X");
        when(noteNoteMapper.selectNoteNoteList(any(NoteNote.class))).thenReturn(Arrays.asList(n1, n2));

        // t=笔记X → %E7%AC%94%E8%AE%B0X
        String tokenText = "[红门](rainote://semantic?link=100&note=7&block=88&table=3&record=42"
                + "&t=%E7%AC%94%E8%AE%B0X)";
        NoteInlineTokenRebuildResult result = service.rebuild(tokenText, 9L, 990L, new NoteInlineTokenMapping());

        assertEquals("红门", result.getRebuiltText(), "降级为纯文本（保留可读文本，剥离令牌外壳）");
        assertEquals(1, result.getReports().size());
        assertEquals(NoteInlineTokenReportEntry.ACTION_DEGRADED, result.getReports().get(0).getAction());
        assertTrue(result.getReports().get(0).getReason().contains("歧义"));
        verify(noteNotelinkMapper, never()).insertNoteNotelink(any());
        verify(noteNotelinkMapper, never()).updateNoteNotelinkCoordinates(any());
    }

    // ============ AE3：页面导航锚点往返（自包含还原） ============

    @Test
    void testRebuild_pageAnchorToken_restoredDirectly() {
        // title=标题 → %E6%A0%87%E9%A2%98；还原元素文本取可读层（正文散文），id 自包含保留
        String tokenText = "[目录](rainote://anchor?id=sec-1&title=%E6%A0%87%E9%A2%98)";

        NoteInlineTokenRebuildResult result = service.rebuild(tokenText, 9L, 990L, new NoteInlineTokenMapping());

        assertTrue(result.getRebuiltText().contains("<c id=\"sec-1\">目录</c>"),
                "页面导航锚点直接还原: " + result.getRebuiltText());
        assertEquals(1, result.getReports().size());
        assertEquals(NoteInlineTokenReportEntry.ACTION_RESTORED, result.getReports().get(0).getAction());
    }

    /** 页内锚点 id 冲突 → 第二枚降级为纯文本 */
    @Test
    void testRebuild_pageAnchorIdConflict_secondDegraded() {
        String tokenText = "[一](rainote://anchor?id=sec-1&title=A)与[二](rainote://anchor?id=sec-1&title=B)";

        NoteInlineTokenRebuildResult result = service.rebuild(tokenText, 9L, 990L, new NoteInlineTokenMapping());

        assertTrue(result.getRebuiltText().contains("<c id=\"sec-1\">一</c>"));
        assertFalse(result.getRebuiltText().contains("rainote://"));
        assertEquals(2, result.getReports().size());
        assertEquals(NoteInlineTokenReportEntry.ACTION_RESTORED, result.getReports().get(0).getAction());
        assertEquals(NoteInlineTokenReportEntry.ACTION_DEGRADED, result.getReports().get(1).getAction());
        assertTrue(result.getReports().get(1).getReason().contains("冲突"));
    }

    // ============ 存量正文往返（serialize → parse → rebuild 无损） ============

    @Test
    void testRebuild_roundTripFromLegacyHtml_lossless() {
        stubIdPathResolution(9000L);
        when(noteNotelinkMapper.selectNoteNotelinkById(100L)).thenReturn(null);

        String legacyHtml = "前缀<a data-type=\"semantic\" data-link-id=\"100\" data-source-id=\"7\""
                + " data-block-id=\"88\" data-table-id=\"3\" data-record-id=\"42\""
                + " data-column-id=\"25\">[红门]</a>后缀";

        // 存量正文经 serialize 转写为等价令牌，再 parse→rebuild
        String serialized = service.serialize(legacyHtml);
        assertEquals(1, service.parse(serialized).size(), "转写后可解析出等价令牌");
        NoteInlineTokenRebuildResult result = service.rebuild(serialized, 70L, 880L, sameInstanceMapping());

        String text = result.getRebuiltText();
        assertTrue(text.startsWith("前缀") && text.endsWith("后缀"), "锚点外文本保留");
        assertTrue(text.contains("data-link-id=\"100\""), "行 id 保留");
        assertTrue(text.contains("data-table-id=\"30\""), "坐标映射到新实例");
        assertTrue(text.contains("[红门]"), "词级文本无损");
    }

    // ============ 字面逃逸与未知类型 ============

    @Test
    void testRebuild_literalEscapedUri_untouched() {
        String text = "格式见 \\[示例](rainote://semantic?link=1) 说明";

        NoteInlineTokenRebuildResult result = service.rebuild(text, 9L, 990L, new NoteInlineTokenMapping());

        assertEquals(text, result.getRebuiltText(), "字面逃逸的 URI 不参与重建");
        assertTrue(result.getReports().isEmpty());
    }

    @Test
    void testRebuild_unknownType_degrades() {
        String tokenText = "[东西](rainote://unknown?link=1)";

        NoteInlineTokenRebuildResult result = service.rebuild(tokenText, 9L, 990L, new NoteInlineTokenMapping());

        assertEquals("东西", result.getRebuiltText());
        assertEquals(NoteInlineTokenReportEntry.ACTION_DEGRADED, result.getReports().get(0).getAction());
    }

    // ============ 写锁（触发级互斥约定） ============

    @Test
    void testRebuild_rejectedWhenWriteLocked() {
        try {
            assertTrue(BackupLockUtil.tryAcquireBackupLock());
            assertThrows(ServiceException.class,
                    () -> service.rebuild("[红门](rainote://semantic?link=1)", 9L, 990L, null));
        } finally {
            BackupLockUtil.releaseLock();
        }
    }

    // ============ 空输入与无标记文本 ============

    @Test
    void testRebuild_noMarkerText_unchanged() {
        String plain = "<p>普通文本</p>";
        NoteInlineTokenRebuildResult result = service.rebuild(plain, 9L, 990L, null);
        assertEquals(plain, result.getRebuiltText());
        assertTrue(result.getReports().isEmpty());
    }
}
