package com.ruoyi.system.domain;

import java.util.HashMap;
import java.util.Map;

/**
 * 行内引用令牌重建的 ID 映射上下文（旧 id → 新 id，按维度拆分）。
 * <p>
 * 由接入链路提供：同实例导入场景携带完整映射；跨实例场景传空映射
 * （各 map 为空 = ID 全部失效，走名称回退）。
 */
public class NoteInlineTokenMapping {

    private Map<Long, Long> noteIds = new HashMap<>();
    private Map<Long, Long> blockIds = new HashMap<>();
    private Map<Long, Long> tableIds = new HashMap<>();
    private Map<Long, Long> recordIds = new HashMap<>();
    private Map<Long, Long> columnIds = new HashMap<>();
    private Map<Long, Long> itemIds = new HashMap<>();
    private Map<Long, Long> linkIds = new HashMap<>();

    public boolean isEmpty() {
        return noteIds.isEmpty() && blockIds.isEmpty() && tableIds.isEmpty()
                && recordIds.isEmpty() && columnIds.isEmpty() && itemIds.isEmpty()
                && linkIds.isEmpty();
    }

    /** 解析单个 id：映射命中返回新 id；映射中无此 id 返回 null（不可解析） */
    public static Long resolve(Map<Long, Long> map, String oldId) {
        if (oldId == null || oldId.isEmpty()) {
            return null;
        }
        try {
            Long oldVal = Long.parseLong(oldId);
            return map.get(oldVal);
        } catch (NumberFormatException e) {
            return null;
        }
    }

    public Map<Long, Long> getNoteIds() {
        return noteIds;
    }

    public void setNoteIds(Map<Long, Long> noteIds) {
        this.noteIds = noteIds;
    }

    public Map<Long, Long> getBlockIds() {
        return blockIds;
    }

    public void setBlockIds(Map<Long, Long> blockIds) {
        this.blockIds = blockIds;
    }

    public Map<Long, Long> getTableIds() {
        return tableIds;
    }

    public void setTableIds(Map<Long, Long> tableIds) {
        this.tableIds = tableIds;
    }

    public Map<Long, Long> getRecordIds() {
        return recordIds;
    }

    public void setRecordIds(Map<Long, Long> recordIds) {
        this.recordIds = recordIds;
    }

    public Map<Long, Long> getColumnIds() {
        return columnIds;
    }

    public void setColumnIds(Map<Long, Long> columnIds) {
        this.columnIds = columnIds;
    }

    public Map<Long, Long> getItemIds() {
        return itemIds;
    }

    public void setItemIds(Map<Long, Long> itemIds) {
        this.itemIds = itemIds;
    }

    public Map<Long, Long> getLinkIds() {
        return linkIds;
    }

    public void setLinkIds(Map<Long, Long> linkIds) {
        this.linkIds = linkIds;
    }
}
