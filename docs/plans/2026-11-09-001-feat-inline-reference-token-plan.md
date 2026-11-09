---
title: "feat: 行内引用令牌——笔记正文引用的通用序列化与重建服务"
type: feat
date: 2026-11-09
origin: docs/brainstorms/2026-11-06-inline-reference-token-requirements.md
---

# feat: 行内引用令牌——笔记正文引用的通用序列化与重建服务

## Summary

实现"行内引用令牌"的后端共享服务：把笔记正文里的语义锚点与页面导航锚点在 HTML 锚点形态与 `rainote://` URI 令牌形态之间双向转换，导入侧按 ID 优先、名称回退的双轨解析目标并重建 NoteNotelink 行、还原锚点元素，失败令牌降级为纯文本并输出结构化报告。本迭代交付格式规范、共享服务与入库路径，验收为服务级一致性测试；具体链路接入与前端消费不在范围（见 origin: docs/brainstorms/2026-11-06-inline-reference-token-requirements.md）。

## Problem Frame

笔记正文的引用只存在于 Editor.js HTML 块内部，正文离开 HTML 语境后锚点丢失或留下死 ID，后端无任何机制能从导出物识别并重建引用。origin 文档已完成需求裁决（A+C 双形态、降级+报告、双轨往返），本文档解决 HOW：令牌语法定稿、共享服务落点、解析与重建路径、服务级验收。

## Requirements

**令牌格式**

- R1. 令牌语法规范定稿：scheme、两类 type 取值、query 参数命名、特殊字符转义与字面文本逃逸约定（落实 origin R1/R3/R4）。
- R2. 序列化与反序列化由单一共享服务实现，任何链路调用同一实现（落实 origin R5/R6）。

**解析与入库**

- R3. 解析器双入口统一识别：HTML 锚点优先（含存量 REVERSE/FORWARD/legacy 变体），URI 令牌次之（落实 origin R7）。
- R4. 同实例导入按 ID 映射精确重建：语义引用重建 NoteNotelink 行（保留原行 id，仅当原行已不存在），正文还原为携带新坐标的锚点元素；页面导航锚点直接还原元素（落实 origin R8）。
- R5. 跨实例导入按令牌携带的目标侧可读标识回退重定位，容错基线为精确→去空格→唯一前缀，歧义即降级；凡经名称回退完成的重建输出溯源条目（落实 origin R9）。
- R6. 解析失败的令牌降级为纯文本并进结构化报告，不阻断主体（落实 origin R10）。

## Key Technical Decisions

- **新建独立服务，不扩展现有锚点服务。** 现有 `NoteBlockContentServiceImpl` 的职责是级联删除时的锚点文本还原；令牌序列化/解析/重建是新的独立能力，新建 `NoteInlineTokenService`（interface + impl，遵循 ruoyi-system 既有 service/serviceImpl 组织）。
- **URI 语法：`rainote://semantic` 与 `rainote://anchor`。** query 参数名镜像锚点 data-* 属性与 NoteNotelink 字段：semantic 携带 `link`（NoteNotelink 行 id）、`note`/`block`（来源侧）、`table`/`record`/`column`/`item`（目标侧）与目标侧可读标识 `t`（目标表归属笔记名）与 `n`（记录显示名）——名称回退匹配键恒为 t+n 组合（t 笔记名下的 n 记录显示名），表名仅作显示层信息不入令牌；anchor 携带 `id` 与 `title`。值按 RFC 3986 percent-encoding。
- **转义与逃逸约定。** 可读文本内 `]` 写作 `\]`、`)` 写作 `\)`、`[` 写作 `\[`、`\` 写作 `\\`；正文中字面出现的 `rainote://` 以前缀反斜杠 `\rainote://` 逃逸，解析时还原为字面文本——未逃逸的一律按令牌解析。
- **名称回退容错基线：精确 → 去空格 → 唯一前缀，歧义即降级+报告。** 与 10-09 表格列导入的容错方向统一；细则（前缀下限、全半角）实现期调参。
- **失败报告沿用 LinkFailure 结构模式**（`NoteDwtableExcelImportServiceImpl` 预检失败清单的形态）：报告条目含块定位、令牌原文、原因、处置动作（RESTORED / RELOCATED / DEGRADED）。
- **重建写入口过 `BackupLockUtil.checkNotLocked()`**，与全部写入口的触发级写锁约定一致。
- **保留原行 id 的前提判断**：仅当该 id 当前空闲（原笔记的 NoteNotelink 行已不存在）时按原 id upsert；否则以新 id 插入并把新 id 回写锚点 `data-link-id`。沿用 `updateNoteNotelinkCoordinates` 的"显式保留原 id"语义。
- **linkNoteId 不入令牌载荷**：重建时由目标数据表归属笔记派生（沿用 COALESCE 兜底规则的规范值语义）。
- **测试模式沿用 `NoteBlockContentServiceImplTest` 先例**：JUnit 5、直接实例化、无 Spring 依赖；fixture 导出物直调共享服务。

## High-Level Technical Design

```mermaid
flowchart TB
  subgraph serialize[序列化（导出侧）]
    A1[正文 HTML 块<br/>a data-type=semantic / c id] -->|原样保留| A2[HTML 导出物]
    A1 -->|转写| A3[URI 令牌<br/>rainote://semantic / rainote://anchor]
  end
  subgraph parse[解析（导入侧，双入口）]
    B1{入口识别} -->|HTML 锚点优先| B2[锚点载荷提取]
    B1 -->|URI 令牌| B3[percent-decode + 逃逸还原]
    B2 --> C{目标解析}
    B3 --> C
    C -->|ID 映射命中| D1[重建 NoteNotelink<br/>保留原 id（空闲时）]
    C -->|名称回退命中| D2[重建 + 溯源条目]
    C -->|失败| D3[降级纯文本 + 报告条目]
    D1 --> E[正文还原锚点元素<br/>data-link-id 回写]
    D2 --> E
  end
```

服务对外三个能力：`serialize`（HTML → 含令牌文本，供纯文本链路转写）、`parse`（含令牌文本 → 解析结果模型），`rebuild`（解析结果 + ID 映射上下文 → NoteNotelink 行 + 还原后正文 + 报告清单）。ID 映射上下文由接入链路提供（旧→新 id 各维度映射，可为空=跨实例场景）。

## Implementation Units

### U1. 令牌模型与序列化器

- **Goal:** 定义令牌规范结构（type + 载荷 + 可读文本）与 `rainote://` 语法常量，实现 HTML 锚点 → URI 令牌的转写。
- **Requirements:** R1, R2
- **Dependencies:** 无
- **Files:** `ruoyi-system/src/main/java/com/ruoyi/system/service/NoteInlineTokenService.java`、`ruoyi-system/src/main/java/com/ruoyi/system/service/impl/NoteInlineTokenServiceImpl.java`、`ruoyi-system/src/test/java/com/ruoyi/system/service/impl/NoteInlineTokenServiceImplTest.java`
- **Approach:** 令牌模型用不可变 POJO（tokenType、payload map、readableText、sourceAnchorHtml）；序列化器遍历块文本中的 `a[data-type=semantic]` 与 `c[id]` 元素（Jsoup），按 KTD 语法转写为 URI 令牌；`<c>` 元素的非标准标签往返保真需在实现时验证 Jsoup parse→serialize 行为（research 残留风险）。
- **Patterns to follow:** `NoteBlockContentServiceImpl` 的 Jsoup 解析与快速过滤标记写法；`NoteDwtableExportPivotServiceImpl` 的 COALESCE 与缓存模式（读取目标侧可读标识时）。
- **Test scenarios:**
  - semantic 锚点（全属性）转写为 `rainote://semantic?...`，query 值 percent-encoding 正确
  - `<c id="sec-1">标题</c>` 转写为 `rainote://anchor?id=sec-1&title=标题`
  - 可读文本含 `]`、`)`、`[` 的转义往返无损（Covers origin AE5）
  - 正文含字面 `rainote://` 文本时的逃逸往返无损
  - 缺 `data-link-id` 的 legacy FORWARD 锚点仍可转写（载荷残缺字段留空）

### U2. 解析器双入口与解析结果模型

- **Goal:** 实现统一解析入口：优先识别 HTML 锚点、其次扫描 URI 令牌，产出解析结果模型（令牌清单 + 无法识别项）。
- **Requirements:** R1, R3
- **Dependencies:** U1
- **Files:** 同 U1 的 service/impl/test 文件
- **Approach:** 解析按块文本字符串执行（与 `restoreAnchors` 的 JSON 字符串递归同一作用域）；HTML 入口复用 U1 的锚点提取；URI 入口扫描未逃逸的 `rainote://`，解析失败（未知 type、畸形 query、percent-decode 失败）的令牌记为不可识别项而非异常。
- **Test scenarios:**
  - HTML 锚点与 URI 令牌混排文本的双入口识别顺序正确
  - 畸形令牌（坏 query、未知 type）产出不可识别项，不抛异常
  - 逃逸的 `\rainote://` 不被解析，还原为字面文本
  - 同一目标被多枚令牌重复引用时各自独立解析

### U3. 目标解析、NoteNotelink 重建与失败报告

- **Goal:** 实现双轨目标解析（ID 映射 → 名称回退）、NoteNotelink 行重建、正文锚点还原与结构化报告输出。
- **Requirements:** R4, R5, R6
- **Dependencies:** U1, U2
- **Files:** 同 U1 的 service/impl/test 文件；`ruoyi-system/src/main/java/com/ruoyi/system/service/impl/NoteInlineTokenServiceImpl.java` 内报告模型；必要时 `ruoyi-system/src/main/resources/mapper/system/NoteNotelinkMapper.xml` 增补按显式 id 插入的语句
- **Approach:** 解析顺序：ID 经映射上下文精确命中 → 目标侧可读标识名称回退（容错基线见 KTD）→ 失败降级。语义引用重建走 `updateNoteNotelinkCoordinates` 同族 upsert（原 id 空闲时保留，否则新 id 并回写 `data-link-id`）；linkNoteId 由目标表归属派生；linkItemId 派生规则：同实例路径在 ID 映射得到 (linkColumnId, linkRecordId) 后，经 NoteDwtableItem 按 (columnId, recordId) 查询派生写入重建行——下游单元格展示、type=25 导出与正文→表格跳转均依赖该字段；跨实例名称回退解析不出列时显式降级（重建行 linkColumnId/linkItemId 为空，RELOCATED 条目注明列/单元格未重连）。入口调用 `BackupLockUtil.checkNotLocked()`。报告条目沿用 LinkFailure 形态并附处置动作。
- **Patterns to follow:** `NoteDwtableExcelImportServiceImpl` L1073-1193 的双轨预检与 `_ID` 解析；`NoteColumnServiceImpl` 级联删除中 restoreAnchors 的锚点-链接联动（本单元是其逆操作）。
- **Test scenarios:**
  - 同实例：映射齐全时 NoteNotelink 重建且原 id 保留、锚点 data-link-id 指向新坐标、linkItemId 派生正确（Covers origin AE1）
  - 同实例但原行仍存在：新 id 插入 + data-link-id 回写，不冲突不覆盖
  - 跨实例：映射为空，目标侧可读标识唯一命中 → 重建 + RELOCATED 溯源条目，重建行 linkColumnId/linkItemId 为空且条目注明列/单元格未重连（Covers origin AE2）
  - 名称回退命中多候选 → 降级 DEGRADED + 报告，主体不受影响（Covers origin AE4）
  - 页面导航锚点直接还原，id 冲突（同页重复 id）→ 降级 + 报告（Covers origin AE3）
  - 重建入口在写锁被持有时拒绝执行

### U4. 服务级一致性测试套件（fixture 驱动）

- **Goal:** 以 fixture 导出物直调共享服务，固化 origin 全部服务级验收场景为回归套件。
- **Requirements:** R1-R6
- **Dependencies:** U1, U2, U3
- **Files:** `ruoyi-system/src/test/java/com/ruoyi/system/service/impl/NoteInlineTokenServiceImplTest.java`（含 fixture 资源，如 `src/test/resources/inlinetoken/*.json`）
- **Approach:** fixture 覆盖五类场景：全属性语义锚点同实例往返、跨实例名称重连、页面导航锚点往返、损坏令牌降级、特殊字符转义往返。断言三产物：NoteNotelink 行状态、还原后正文、报告清单。
- **Patterns to follow:** `NoteBlockContentServiceImplTest`（JUnit 5、直实例化、无 Spring）。
- **Test scenarios:**
  - 五类 fixture 各一条端到端用例（serialize → parse → rebuild 全链）对应 origin AE1-AE5
  - raw HTML 锚点正文不经 serialize 直接 parse→rebuild，断言 NoteNotelink 行 id 保留与 data-link-id 回写（Covers origin AE1 的 HTML 锚点入口）
  - 存量正文（仅 HTML 锚点、无令牌）经 serialize 转写为等价令牌，parse→rebuild 后与原锚点行为一致（往返无损）；HTML 导出链路不经 serialize、锚点原样保留
  - 报告清单字段完整性（块定位、令牌原文、原因、处置动作）

## Scope Boundaries

- 具体链路接入（Excel 表格链路、SQL 导入、整机备份）不在本次范围，链路改造另行立项；端到端往返验证随链路项目交付。
- 成套迁移（表+笔记）的导入顺序约束与两侧降级语义（表格侧零写入门 vs 笔记侧降级+报告）不在本服务迭代裁决，作为必答题随链路接入项目交付。
- 10-09 已覆盖的表格列往返（type=21/25 Excel 双列方案、入链重指向）不重做。
- 前端 Editor.js 生产/消费令牌的交互改造归前端项目协同，本计划以后端协议为契约。
- 不做存量悬空锚点的批量体检/修复工具。

## Risks & Dependencies

- **`<c>` 非标准元素的 Jsoup 往返保真未验证**：实现 U1 时首先验证 parse→serialize 逐字节保真；不保真则 `<c>` 转写改走属性对（id/title）编解码，HTML 入口直接还原。
- **contract-first 格式冻结风险**：首个链路项目接入前冻结本计划定稿的令牌语法；接入发现约束时按 RFC 3986 query 参数扩展，不破坏既有令牌解析。
- **名称回退与 10-09 表格侧容错规则分叉**：本计划已设统一基线（精确→去空格→唯一前缀），实现期两处不得各自调参。
- **依赖**：ID 映射上下文由未来链路提供；本迭代测试以内存构造映射覆盖。

## Sources & Research

- `docs/brainstorms/2026-11-06-inline-reference-token-requirements.md` — 需求裁决与已核实代码事实
- `ruoyi-system/src/main/java/com/ruoyi/system/service/impl/NoteBlockContentServiceImpl.java` L30-34、L151-174、L188-229 — 锚点解析/还原/匹配谓词现状
- `ruoyi-system/src/main/resources/mapper/system/NoteNotelinkMapper.xml` L7-18、L44-69、L120-139 — 字段、COALESCE 查询、保留 id 的 upsert
- `ruoyi-system/src/main/java/com/ruoyi/system/service/impl/NoteDwtableExcelImportServiceImpl.java` L313-359、L1073-1193 — LinkFailure 形态、双轨预检、BackupLockUtil 写锁检查
- `ruoyi-system/src/main/java/com/ruoyi/system/service/impl/NoteDwtableExportPivotServiceImpl.java` L472-589 — 目标侧名称解析与缓存模式
- `ruoyi-system/src/main/java/com/ruoyi/system/service/impl/NoteColumnServiceImpl.java` L581-694 — 锚点-链接联动的逆操作参照
- `ruoyi-system/src/test/java/com/ruoyi/system/service/impl/NoteBlockContentServiceImplTest.java` — 服务级测试模式先例
- `notepad/src/components/editorjs/index.vue` L514-519 — `<c id=...>` 前端消费形态
