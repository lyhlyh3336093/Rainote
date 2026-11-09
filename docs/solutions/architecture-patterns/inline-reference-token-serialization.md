---
title: "行内引用令牌：A+C 双形态序列化与 NoteInlineTokenService 重建机制"
module: "笔记正文行内引用"
date: "2026-11-09"
problem_type: architecture_pattern
component: service_object
severity: medium
applies_when:
  - "序列化正文内可失效的引用标记（语义锚点、页内导航锚点、URI 令牌）"
  - "引用重建需在 ID 精确映射与名称回退之间取舍"
  - "数据库 LIKE 子串语义需在应用层收口为精确匹配"
related_components:
  - "database"
tags:
  - inline-reference-token
  - serialization
  - dual-track
  - idempotent-rebuild
  - degradation
---

# 行内引用令牌服务的设计守则：转义对称、实体安全、名称回退收口与重建幂等

## Context

笔记正文的行内引用需要一个贯穿「编辑器 HTML ↔ 导出文本 ↔ 导入重建」三态的通用令牌协议。实现位于 `ruoyi-system/src/main/java/com/ruoyi/system/service/impl/NoteInlineTokenServiceImpl.java`：serialize 用 Jsoup 快速过滤后把 HTML 锚点转写为 `[可读文本](rainote://type?query)` URI 令牌（RFC 3986 percent-encoding，可读文本 `\] \) \[ \\` 转义，t/n 可读标识仅在此路径富化）；parse 双入口（HTML 锚点优先复用纯函数构建器、URI 令牌次之容忍畸形载荷）；rebuild 双轨（ID 映射精确重建 → t+n 名称回退 → 失败降级纯文本）并输出 RESTORED/RELOCATED/DEGRADED 全量处置报告。评审暴露的四类静默失真教训均已修复并固化为守则。需求裁决见 `docs/brainstorms/2026-11-06-inline-reference-token-requirements.md`，实现计划见 `docs/plans/2026-11-09-001-feat-inline-reference-token-plan.md`。

## Guidance

### 1. 字面逃逸必须读写双侧对称

serialize 在锚点替换**之前**遍历文本节点，为未逃逸的 `rainote://` 补反斜杠前缀（`escapeLiteralTokenScheme`；已逃逸出现保持不变，避免双重逃逸）。parse/rebuild 用同一 `isEscapedBackslash`（连续反斜杠奇偶计数）判定 `literalEscaped` 并跳过字面出现。只有读侧判定、没有写侧写入，用户正文手写的 scheme 会在下一次导入中被误当活令牌吃掉。

### 2. 扫描在反转义文本上进行，非令牌段输出前必须重新转义

块文本是 HTML：serialize 产出的令牌经 Jsoup 序列化后 `&` 变 `&amp;`，扫描前先 `Parser.unescapeEntities` 全文反转义；但 rebuild 拼接输出时，令牌以外的字面段必须走 `escapeHtmlEntities`（幂等：已转义段还原后再次转义回到原形）。全文反转义后原样拼回，会把用户文本里被转义的 `&lt;script&gt;` 复原成活标记。

### 3. 名称回退的「唯一命中」必须在应用层收口，不能信任 Mapper 的 LIKE 语义

`selectNoteNoteList`/`selectNoteRecordList` 按名称查询是 LIKE 子串包含语义，直接 `size()==1` 判唯一会把「子串恰好只剩一条命中」当「精确命中」，静默接错线且随库中数据漂移。统一收口为 `filterTolerant` 容错链：精确全等 → 去空格全等 → 唯一前缀（前缀多命中整体返回交调用方判歧义）；t/n 均必填，缺 n 禁止退化为「全表唯一记录即命中」。

### 4. rebuild 必须幂等：映射值直通 + 原 id 归属校验

`resolveIdOrPassThrough` 既查映射键也 `containsValue`——先前重建产物的新 id 二次进入原样通过。NoteNotelink 重建按四段决策：映射命中按新 id 更新 → 原 id 空闲按原 id 恢复插入（正文锚点 `data-link-id` 不断链）→ 原 id 被占且占用行同源（noteId 相等，即同一逻辑链接的先前重建）幂等 upsert → 异源插新行并回写锚点。否则重复导入堆重复行，或覆写他人占用行。

### 5. 外围配套惯例

- 快速过滤：不含 `data-type="semantic"` / `<c id=` / `rainote://` 任一标记直接跳过，避免 Jsoup round-trip 损坏无辜内容。
- run 级缓存：同目标可读标识、解析结果、item 查询在一次 serialize/rebuild 调用内只落库一次（对齐导出侧 noteTitleCache 惯例）。
- 派生字段不入令牌载荷：linkItemId 经 NoteDwtableItem 按 (列, 记录) 派生、linkNoteId 由目标表归属派生，重建时算出。
- 重建写入口过 `BackupLockUtil.checkNotLocked()`；降级必须写全量处置报告，禁止静默丢弃。

## Why This Matters

令牌协议横跨用户自由文本、HTML 序列化、URI 语法、数据库回写四个各自有转义与唯一性规则的层。任何一侧转义不对称或唯一性误判都不会抛错，只会**静默失真**：正文被改写、被转义的用户文本复活成标记、引用接错目标、重复导入堆重复行——全部事后才可见且难以归因。全量处置报告把每次降级显式留痕，是把「静默」变「可审计」的兜底。

## When to Apply

- 设计任何「结构化标记嵌在自由文本中」的双向编解码协议（serialize/parse 双端）。
- 复用 Mapper 模糊查询做精确匹配判定，或实现名称类回退重定位。
- 导入/重建逻辑可能对同一数据执行多次（幂等性要求）。
- 在 HTML 语境中扫描非 HTML 语法的子串并替换输出。

## Examples

**Before（名称回退）**——LIKE 子串命中即当作唯一（问题形态）：

```java
List<NoteRecord> records = noteRecordMapper.selectNoteRecordList(query);
if (records.size() == 1) { r.recordId = records.get(0).getId(); } // n="项目" 命中 "我的项目" 也接线
```

**After**——应用层容错过滤收口，歧义显式降级：

```java
List<NoteRecord> records = filterTolerant(likeRecords, NoteRecord::getName, n);
// 精确全等 → 去空格全等 → 唯一前缀；0 命中或多命中 → "记录名歧义/不存在" DEGRADED + 报告
```

**Before（URI 重建）**——反转义后的全文原样拼回（问题形态）：

```java
String unescaped = Parser.unescapeEntities(text, false);
// ... 令牌段替换后直接 append(unescaped.substring(lastEnd, start)) → 被转义的用户 HTML 复活
```

**After**——非令牌字面段重新转义（幂等）：

```java
sb.append(escapeHtmlEntities(unescaped.substring(lastEnd, start))).append(replacement);
```

**Before（rebuild 幂等）**——缺映射值直通与归属校验时的失败形态：

```java
noteNotelinkMapper.insertNoteNotelink(row); // 二次导入再插一行重复 link，或覆写他人占用行
```

**After**——四段决策（映射更新 / 空闲恢复 / 同源 upsert / 异源新行）：

```java
Long mappedLink = ctx.resolve(ctx.getLinkIds(), origLink);
if (mappedLink != null) { row.setId(mappedLink); updateNoteNotelinkCoordinates(row); return mappedLink; }
// 未映射：原 id 空闲按原 id 恢复；被占且 existing.getNoteId() 等于本次 noteId → 幂等 upsert；否则插新行回写锚点
```

## Related

- `docs/solutions/design-patterns/excel-link-column-round-trip-disciplines.md` — 表格链接侧的先行实例：纪律5（ID 优先/名称回退/三类失败处置）与纪律6（NoteNotelink 行 id 保活重建）在本场景共享，但实现分叉（正文行内引用经共享服务 serialize/parse/rebuild，非 Excel 双列）。
- `docs/solutions/database-issues/notelink-linknoteid-null-recovery.md` — linkNoteId 写入侧规范值原则，本服务重建路径全部派生写入。
- `docs/solutions/architecture-patterns/multitable-sql-import-pipeline.md` — 同族 round-trip 契约（只承诺自产格式、畸形宽松跳过）。
- `CONCEPTS.md` — Inline Reference Token、Page Anchor、Dual-Track Round-Trip 词条。
