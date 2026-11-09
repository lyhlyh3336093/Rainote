---
date: 2026-11-06
topic: inline-reference-token
---

# 行内引用令牌：笔记正文引用的通用序列化类型需求

## Summary

定义新类型"行内引用令牌（Inline Reference Token）"：笔记正文里语义锚点与页面导航锚点的通用序列化格式，配套后端统一的序列化、解析与入库路径——导入时解析令牌、重建 NoteNotelink 行、正文还原为真实锚点元素。令牌有两个等价物理形态：HTML 锚点（存量兼容）与 `rainote://` URI 令牌（任何纯文本导出物可用）。

## Problem Frame

笔记正文的引用目前只存在于 Editor.js HTML 块内部：语义锚点以 `<a data-type="semantic" data-link-id=... data-table-id=... data-record-id=...>` 元素形态嵌在正文里，页面导航锚点以 `<c id=...>` 元素形态嵌在正文里。正文一旦离开 HTML 语境（纯文本导出、复制粘贴、跨实例迁移），锚点要么整体丢失、要么留下死 ID——后端没有任何机制能从导出物里识别"这里曾有一个引用"并重建它。

既有工作只覆盖表格侧：2026-10-09 的链接列需求（type=21/25 Excel 往返）已确立双轨往返原则且部分落地，但其 R6 明确接受"Excel 无法还原 blockId 词级定位"的锚点降级，且作用对象是表格列单元格，不是正文行内引用。正文引用的序列化目前完全空白。

## Key Decisions

- **A+C 融合：双形态而非单一语法。** 存量 HTML 锚点形态即机读主轨，零迁移成本；新格式补一个 URI 令牌形态作为通用序列化层。解析器双入口统一识别。纯括号语法方案（wiki 式）被否：非 markdown 标准、需自定义转义、外部渲染器显示原始标记。
- **失败降级+报告，而非零写入。** 引用令牌解析失败（目标不存在/名称歧义）时降级为纯文本（保留可读层），笔记主体照常导入，失败项进结构化报告。这是对 10-09 表格列"任一失败零写入"哲学的有意分化：表格导入是数据录入（完整性优先），正文是散文（引用损坏不应阻断主体）。
- **ID+名称双轨，延续既有原则。** 同实例场景按机读 ID 精确重建（含词级 data-link-id）；跨实例场景 ID 失效，按可读文本（笔记名/记录名）回退重定位。与 CONCEPTS.md 已确立的双轨往返（Dual-Track Round-Trip）一致。
- **页面导航锚点按"仅正文还原"设计。** `<c id=...>` 已核实为页内导航锚点：元素只带 id 与标题文本，目标在本页内、完全自包含，不涉及 NoteNotelink 等入库实体。其往返只需保留元素形态，机读载荷近零。

## Requirements

**令牌格式规范**

- R1. 行内引用令牌为一个规范结构：引用类型（语义引用 / 页面导航锚点）+ 机读载荷 + 可读文本；两个物理形态语义等价、可互换——HTML 锚点形态（语义锚点 `<a data-type="semantic">` 与页面导航锚点 `<c id=...>` 原样）与 URI 令牌形态（`[可读文本](rainote://<type>?<query>)`）。
- R2. 语义引用令牌的机读载荷覆盖 NoteNotelink 的七个定位字段：链接行 id、来源侧（笔记 id、块 id）、目标侧（数据表 id、记录 id、列 id、单元格 id）；linkNoteId（目标表格归属笔记 id）不入载荷，重建时由目标数据表的归属笔记派生（沿用既有 COALESCE 兜底规则的规范值语义）。令牌另须承载目标侧可读标识（目标表归属笔记名，或表名+记录显示名）作为跨实例名称回退的匹配键；可读文本为正文锚点的原始可见文本（锚词，与存量锚点 innerText 及 contextText/itemValue 的纯锚词语义一致），来源笔记名仅作显示层信息。
- R3. 页面导航锚点令牌的机读载荷仅锚点 id 与标题，与语义引用共用 scheme、以类型区分。
- R4. 令牌嵌入纯文本环境（markdown、纯文本文件、复制粘贴）必须无歧义：可读文本与载荷中的特殊字符有明确转义约定，往返后可无损还原。

**导出侧**

- R5. HTML 链路语义锚点原样保留（存量形态即机读主轨，不做任何转换）；纯文本链路（markdown、纯文本文件、复制粘贴等 HTML 无法存活的渠道）将锚点转写为 URI 令牌。
- R6. 序列化与反序列化以后端共享服务实现，任何导出/导入链路调用同一实现，不允许各链路自造解析。

**导入侧**

- R7. 解析器按统一识别顺序双入口处理：优先识别 HTML 锚点（含存量形态），其次解析 URI 令牌。
- R8. 同实例导入：按机读 ID 经旧→新映射精确重建。语义引用重建 NoteNotelink 行并保留原行 id（沿用既有"保留原 id/blockId"的重建机制，避免正文锚点 data-link-id 断链），正文还原为携带新坐标的锚点元素；页面导航锚点直接还原元素。"保留原行 id"仅当原笔记的 NoteNotelink 行已不存在（导入前被替换/删除）时适用；原笔记仍在时再次导入不承诺行 id 不变，以新行 id 回写锚点 data-link-id。
- R9. 跨实例导入：ID 不可解析时按令牌携带的目标侧可读标识（目标表归属笔记名，或表名+记录名）回退重定位，命中即重建；重定位规则对齐既有名称解析容错原则。凡经名称回退（而非 ID 精确映射）完成的重建，必须在导入结果中输出"重定位"溯源条目，使唯一但可能错误的命中可事后审计。
- R10. 失败语义：解析失败的令牌降级为纯文本（保留可读文本），笔记主体照常导入；每个失败项在导入结果中带定位与原因的结构化报告。

## Key Flows

- F1. 语义引用同实例往返
  - **Trigger:** 含语义锚点的笔记正文经导出后在本实例（或同库重装）导入。
  - **Steps:** 导出锚点原样保留 → 导入识别 HTML 锚点 → ID 映射 → 重建 NoteNotelink（保留原行 id）→ 正文还原锚点元素。
  - **Outcome:** 引用可跳转，词级定位（data-link-id）无损。
  - **Covers:** R1, R2, R5, R7, R8
- F2. 语义引用跨实例导入
  - **Trigger:** 导出物导入到另一个部署，机读 ID 全部失效。
  - **Steps:** ID 解析失败 → 按令牌携带的目标侧可读标识（表归属笔记名/表名+记录名）回退重定位 → 命中即按新实例坐标重建。
  - **Outcome:** 目标侧已存在时引用在新实例中重连，重定位生成溯源条目；未命中者降级为纯文本并报告（前置时序假设见 Dependencies：目标表及记录须先于笔记导入存在，避免与 10-09 表格侧零写入门形成顺序死锁）。
  - **Covers:** R7, R9, R10
- F3. 页面导航锚点往返
  - **Trigger:** 含 `<c id=...>` 的正文经导出再导入。
  - **Steps:** 序列化保留锚点 id 与标题 → 导入直接还原元素。
  - **Outcome:** 页内跳转无损，不涉及链接表。
  - **Covers:** R3, R8
- F4. 损坏引用降级
  - **Trigger:** 令牌目标在导入环境中不存在且名称不可唯一匹配。
  - **Steps:** 解析失败 → 令牌降级为纯文本 → 失败项进报告。
  - **Outcome:** 笔记主体照常入库，用户持报告修复或重导。
  - **Covers:** R10

```mermaid
flowchart TB
  A[正文 HTML 块<br/>语义锚点 + 页面导航锚点] -->|HTML 链路：原样保留| E[导出物]
  A -->|纯文本链路：转写 URI 令牌| E
  E --> P[导入解析器]
  P -->|HTML 锚点优先| R{ID 可解析?}
  P -->|URI 令牌次之| R
  R -->|同实例：ID 映射| B1[重建 NoteNotelink<br/>+ 正文还原锚点]
  R -->|跨实例：名称回退| B1
  R -->|失败| B2[降级纯文本<br/>+ 结构化报告]
```

## Acceptance Examples

- AE1. **语义引用同实例往返（Covers R2, R5, R8）** — Given 笔记正文 fixture 含词级语义锚点（原笔记的 NoteNotelink 行已不存在）；When 正文经共享解析/重建服务处理（HTML 锚点入口）；Then NoteNotelink 行重建且行 id 不变、锚点 data-link-id 指向新坐标、跳转目标正确。
- AE2. **跨实例名称重连（Covers R7, R9）** — Given 同一导出物导入到无任何相同 ID 的实例，且目标表已先导入存在；When 导入；Then 以目标表归属笔记名+记录名唯一命中的引用按新实例坐标重建并生成重定位溯源条目，跳转目标正确。
- AE3. **页面导航锚点往返（Covers R3）** — Given 正文 fixture 含 `<c id="sec-1">标题</c>`；When 经纯文本链路转写为 URI 令牌再经共享解析服务导入；Then 元素还原，页内目录跳转正常。
- AE4. **损坏令牌降级（Covers R10）** — Given 某语义引用的目标笔记已删除、目标侧可读标识无法唯一匹配；When 导入；Then 该令牌位置显示为纯文本可读层，导入结果报告含其定位与原因，笔记其余内容完整入库。
- AE5. **转义无损往返（Covers R4）** — Given 可读文本含 `]`、`)` 等特殊字符的语义引用令牌；When 纯文本链路转写再经共享解析服务导入；Then 令牌无损还原为等价锚点、不与 markdown 语法冲突。

## Success Criteria

- 服务级一致性测试通过（fixture 导出物直调共享序列化/解析/重建服务）：同实例语义引用重建后可跳转、词级定位保留、NoteNotelink 行 id 不变。
- 服务级测试下页面导航锚点 id 与标题往返无损。
- 每个失败令牌都有定位与原因报告，且不阻断笔记主体导入。
- 存量正文（无令牌化的旧锚点）行为不受影响。
- 端到端往返验证（真实链路导出→导入）随链路接入项目交付，不在本迭代验收口径内。

## Scope Boundaries

- 具体链路接入（Excel 表格链路、SQL 导入、整机备份）不在本次范围：本次交付格式规范、共享序列化/解析服务与入库路径，链路改造另行立项。端到端往返验证随链路接入项目交付；本迭代的验收以服务级一致性测试执行（见 Success Criteria）。
- 10-09 需求已覆盖的表格列往返（type=21/25 Excel 双列方案、入链重指向）不重做。
- 前端 Editor.js 生产/消费令牌的交互改造归前端项目协同，本需求以后端协议为契约。
- 不做存量悬空锚点的批量体检/修复工具。

## Dependencies / Assumptions

已核实的代码事实（file:line 均相对仓库根）：

- 语义锚点选择器与属性集 `a[data-type=semantic]` / `data-link-id`、`data-column-id`、`data-table-id`、`data-record-id`，含 REVERSE/FORWARD/legacy 三条匹配路径（`ruoyi-system/src/main/java/com/ruoyi/system/service/impl/NoteBlockContentServiceImpl.java` L30-34、L151-174、L188-229）。
- NoteNotelink 为语义链接入库本体，字段 id/contextText/noteId/blockId/linkNoteId/linkDwTableId/linkRecordId/linkColumnId/linkItemId/itemValue（`ruoyi-system/src/main/resources/mapper/system/NoteNotelinkMapper.xml` L7-18）；已有 `insert ... on duplicate key update` 形态的坐标重建 SQL，显式保留原 id 以避免正文锚点断链（同文件 L120-139）。
- 页面导航锚点为页内导航：前端从块文本扫描 `<c id=...>` 元素入 anchorStore，载荷仅 `c.id`（跳转目标）与 `c.textContent`（标题），完全自包含（`notepad/src/components/editorjs/index.vue` L514-519）。
- 编辑器前端在本仓库 `notepad/` 目录；`ruoyi-ui/` 中无语义锚点相关代码。
- type=25 语义关联列当前未被 Excel 导入排除（`ExcelColumnMatcher.java` L79-87，`EXCLUDED_TYPES` 为 20/23/24/26），10-09 表格列方案已部分落地。
- 既有失败与容错哲学：双轨往返（ID 优先、名称回退、歧义即失败）见 `CONCEPTS.md` Dual-Track Round-Trip、Import Precheck 条目；表格列零写入裁决见 `docs/brainstorms/2026-10-09-link-column-import-export-requirements.md`。

关键假设：跨实例"表+笔记"成套迁移须先导目标数据表及记录、后导笔记——先导表会因 10-09 表格侧零写入门被整体阻断（其语义列条目按笔记名解析来源笔记必然未命中），先导笔记则令牌全部降级且无法事后回填。成套迁移的导入顺序与两侧降级语义归规划必答。

## Outstanding Questions

**Deferred to Planning**

- URI scheme 名称定稿（`rainote://` 为提案）与 query 参数命名约定；页面导航锚点与语义引用的 type 取值。
- R4 转义约定细则：可读文本含 `]`、`)`、分隔符时的编码方式。
- R9 名称回退的容错规则细则（前缀下限、去空格、全半角），与 10-09 规划遗留的容错明细一并统一。
- 词级还原在降级链路的边界：URI 令牌是否携带块 id 以支持同实例词级恢复（跨实例接受降级）。
- `<c id=...>` 的 id 生成规则（前端职责）与导入时同 id 冲突的处理。

## Sources

- `CONCEPTS.md` — Semantic Link Column (type=25)、NoteNotelink、Dual-Track Round-Trip、Import Precheck 条目
- `ruoyi-system/src/main/java/com/ruoyi/system/service/impl/NoteBlockContentServiceImpl.java` — 语义锚点解析/恢复现状
- `ruoyi-system/src/main/resources/mapper/system/NoteNotelinkMapper.xml` — 语义链接存储与保留 id 的重建 SQL
- `notepad/src/components/editorjs/index.vue` — 页面导航锚点与语义锚点角标的前端形态
- `ruoyi-system/src/main/java/com/ruoyi/system/service/impl/ExcelColumnMatcher.java`、`NoteDwtableExportPivotServiceImpl.java` — 表格列导入导出现状
- `docs/brainstorms/2026-10-09-link-column-import-export-requirements.md` — 表格列往返的既有裁决
