# Concepts

Shared domain vocabulary for this project — entities, named processes, and status concepts with project-specific meaning. Seeded with core domain vocabulary, then accretes as ce-compound and ce-compound-refresh process learnings; direct edits are fine. Glossary only, not a spec or catch-all.

## Note System

### NoteColumn
A column definition in a data table (note_dwtable). Each column has a type that determines its behavior and data storage model. Key types include type=21 (double link) and type=26 (lookup).

### Double Link Column (type=21)
A bidirectional association column that stores direct links between records across tables. Its item stores `linkRecordId` (comma-separated target record IDs) and `linkColumnId` (the target column ID). Paired columns across tables reference each other via `back_field_id` in their property JSON.

### Lookup Column (type=26)
A computed column that derives its value from a double link column's associated records. Its item does NOT store `linkRecordId` or `linkColumnId` — these are always NULL. Instead, its property JSON contains `double_link_column_id` (pointing to a double link column) and `source_column_id` (pointing to the column whose values to display). To resolve a lookup value, follow: lookup column -> double_link_column_id -> find that column's item -> get linkRecordId -> query source_column_id values for those records.

property JSON中可携带 `dedupe` 布尔开关。为true时，派生结果中的重复值会被折叠，同时保留插入顺序（通过 `LinkedHashMap.putIfAbsent`），使展示、存储、集合运算源三条路径都接收到去重后的输入。切换 `dedupe` 不是只读的展示变更——Lookup列的存储值是反规范化缓存，因此该切换会触发Lookup列本身的全表重算，以及所有引用该列的集合运算列的全表重算。列更新路径和 `deduplicate` 端点都必须调用两步级联（`recomputeLookupColumnValues` + `recomputeSetOperationsForLookup`）；只调用第一步会导致依赖的集合运算列保持陈旧。

### Set Operation Column
A column whose value is computed by performing set operations (union, intersection, subtraction, complement) on the linkRecordId lists of two other columns (A and B). Uses `CollectionUtils` operations on linkRecordId, then reverse-looks up values from a mapping.

### Semantic Link Column (type=25)
A column linking a note to a multi-dimensional table cell/record. Distinct from type=21 (record↔record) and type=26 (derived lookup): it expresses the note↔table relationship. Its anchor representation inside note text is the `<a data-type="semantic">` element produced by the SemanticLink Editor.js inline tool (separate from the `<c id=...>` page-navigation anchor system). The link record is stored as a NoteNotelink row (id, noteId, blockId, linkNoteId, linkDwTableId, linkRecordId, linkColumnId, linkItemId, contextText, itemValue). Forward direction (note→table) is implemented; reverse direction (table→note) extends it to word-level granularity, where each anchor carries a unique `data-link-id` equal to the NoteNotelink id so a cell can address a specific selected word among many.

`linkNoteId`（目标多维表格的归属笔记 id）与 `linkDwTableId`（目标数据表 id）共同定位跳转目标，URL 形如 `/base/{linkNoteId}/{linkDwTableId}`。`linkNoteId` 是反向语义关联功能引入时才加入创建路径的，此前创建的历史记录该字段为 null；查询时需 LEFT JOIN NoteDwtable 并用 `COALESCE(linkNoteId, NoteDwtable.noteId)` 兜底，否则跨标签页跳转会因 noteId 缺失而失败。

### Inline Reference Token (行内引用令牌)
The serialization type for inline references inside note body content (semantic anchors and page-navigation anchors): one canonical structure (reference type + machine payload + readable text) with two interchangeable physical forms — the legacy HTML anchor form (`<a data-type="semantic">`, `<c id=...>`) and a `rainote://` URI token form that survives plain-text environments. Import resolves tokens with HTML-anchors-first ordering, rebuilds NoteNotelink rows preserving original row ids, restores anchor elements in content, and on resolution failure degrades the token to plain text with a structured report — a deliberate fork from the table-column zero-write philosophy (prose degradation beats blocking the note body). Implemented by the shared serialize/parse/rebuild service; design disciplines (escape symmetry, entity safety, app-layer name-fallback containment, idempotent rebuild) in `docs/solutions/architecture-patterns/inline-reference-token-serialization.md`.

### Page Anchor (页面导航锚点)
The `<c id=...>` element in note block text: an in-page navigation anchor whose payload is only `id` (the jump target within the same note) and textContent (the title) — fully self-contained, involving no NoteNotelink row and no cross-entity resolution. The frontend scans block text for `<c>` elements into an anchorStore to build the page outline. Round-trip needs no resolution: preserve id + title, restore the element. Distinct from the semantic anchor system (`<a data-type="semantic">`), which links to table cells via NoteNotelink.

### NoteDwtable
A multi-dimensional table data table owned by a note. Its `id` is the data-table primary key; its `noteId` is the owner note that hosts the table view. NoteNotelink's `linkDwTableId` references this `id`, and the owner `noteId` is the value NoteNotelink's `linkNoteId` should hold.

### NoteRecord
A row of a data table. A row's cells are NoteDwtableItems; the row itself carries only table-level attributes (owning table, view, ordering, display name).

A row's display name is derived, not user-authored: it takes the value of the table's leftmost text column (type=1), and is empty when the table has no such column or the cell is empty. Ordering is driven by the `sort` attribute with an intentional divergence between creation paths: UI-created rows carry no sort (null sorts first under ascending order), while imported rows are appended with monotonically increasing sort starting from the current maximum — so UI rows cluster at the top of a table and imported rows settle below them.

`viewId` is a **visibility-required affiliation, not optional metadata**: the grid data endpoint (`/system/record/dataList`, `selectDataListByDwtableId`) unions records per each view's viewId — a row with NULL viewId is invisible in the grid even though it exists in the database. Every creation path must assign it (UI add passes the current view; Excel and SQL imports assign the table's first view via `resolveDefaultViewId`).

### NoteNotelink
A link record representing a semantic association between a note and a multi-dimensional table cell, persisted per anchor. `noteId`/`blockId` identify the source note and block; `linkDwTableId`/`linkColumnId`/`linkItemId`/`linkRecordId` identify the target cell; `linkNoteId` is the target table's owner note id (used as the navigation URL's first segment). Historical rows may have null `linkNoteId` — see the Semantic Link Column entry for the recovery rule.

### Dual-Track Round-Trip (双轨往返)
The identity mechanism for link-column Excel round-trips: a machine-anchor `_ID` companion column is consumed first for exact reconstruction, and readable-name parsing serves only as the fallback for externally authored data lacking IDs.

When ID and name disagree, ID wins and the name is treated as user-edited prose. The name-fallback pipeline (whole-entry first, then exact, then normalized, then unique-prefix matching) treats ambiguity as hard failure — zero-write for the whole import. Machine anchors dissolve the duplicate-name, empty-name, and name-derivation-column-drift problems that pure-name schemes cannot solve.

### Declared Target Set (互指声明集)
The set of targets a double link column's cells declare in an import plan; paired-column back-entries survive replace-import repointing only when the opposite side's declared set still contains their record.

Deleting a forward link in the Excel removes the target from the declared set, so the corresponding back-entry is entry-level cleared and reported — preserving the mutual-reference symmetry the UI continuously maintains. One-way relation columns (type=18) have no mutual-reference semantics and repoint unconditionally; this fork is intentional.

### back_field_id
A property in type=21 columns that references the paired column in the other table. If column 3262 has `back_field_id=3263`, then column 3263 has `back_field_id=3262`. This pairing is essential for indirect trigger matching in set operations.

### Column Default Value (列默认值)
A per-column configurable default stored in the column's settings, supported only by six base column types (1 text, 2 number, 3 single-select, 4 multi-select, 5 date, 7 checkbox). Relation columns (18/21), derived columns, and system columns do not support it. It applies to import filling and UI new-record prefill only — never backfills existing records. In the Excel import chain it is the first-priority source for missing parameters; when absent, the precheck dialog asks the user.

### Import Precheck (导入预检)
The first stage of two-stage Excel import: parse the workbook, map columns, run relation text matching (type=18 columns), and aggregate all blocking issues — without writing to the database. Blocking issues fall into three classes: missing parameters (user fills values / record selections in the supplement dialog), ambiguity items (pre-selected lowest-sort, re-selectable), and linkFailures (type=21/25 link resolution failures and re-pointing name ambiguities) — linkFailures admit no supplement: the confirm button stays disabled while any exists (zero-write gate), and the Excel file must be fixed and pre-checked again. Only after the user confirms does stage two execute the single-transaction import.

### Relation Text Matching (关联文本匹配)
The mechanism by which Excel import resolves single-link column (type=18) values: the cell's record-name text (comma-separated, from the export-time "列名_文本" column or plain external data) is matched against `NoteRecord.name` of the target linked table's existing records. Ambiguity (same-name records) resolves to the lowest-sort record; a miss is treated as a missing parameter routed to the record-picker dialog; an empty cell simply means no relation. The "列名_ID" column from round-trip exports is still ignored for 18. Type 21/25 columns have since moved to a dual-track scheme — "列名_ID" first, then LinkNameResolver name fallback, with hard failure on ambiguity — so their `列名_ID` column is now consumed rather than ignored.

### Link Re-pointing (入链重指向)
After a replace-style import rebuilds a table's records with new IDs, incoming links from other tables that targeted the old records are re-pointed to the new ones. The primary path is an exact "old item → new item" ID mapping: the import Excel's leading `record_id` column carries the old record id, the importer back-fills the new id after insert, and each incoming entry is rewritten by ID — updating the three fields `linkRecordId`, `linkItemId`, and `value` in place. Name matching survives only as the fallback for externally hand-written files that carry no `record_id`. Failure handling is three-way: a name-fallback ambiguity goes into the linkFailures list and blocks the whole import (zero writes); a target that verifiably no longer exists, or whose mutual-link declaration has vanished, is cleared at cell level and reported in the import result. Coverage: other tables' type=21 paired columns and type=18 incoming links — 18 columns are re-pointed unconditionally (a one-way link has no reciprocal declaration to consult). NoteNotelink target rows are not re-pointed here; they are rebuilt along with the type=25 column.

### NoteDwtableItem
A cell in the data table, identified by recordId + columnId. For type=21 columns, stores `value`, `linkRecordId`, and `linkColumnId`. For type=26 columns, these link fields are NULL — the data lives in the referenced double link column's item.

## VIP System

### 充值申请 (Recharge Request)
The unit of the VIP payment loop: a user picks a duration tier, pays via the admin-uploaded static WeChat/Alipay QR code, and submits a payment-proof screenshot (with optional note). The request carries status (pending / approved / rejected with admin message); approval opens VIP for the tier's duration, rejection leaves a visible message and allows resubmission. Exists because static personal QR codes have no payment callback — manual admin confirmation IS the closure mechanism.

### 存量保留，只限新增 (Grandfathering, limit-new-only)
The VIP expiry policy: content created while VIP (over-quota notes, attachments, advanced columns) remains fully accessible and editable after expiry; only *creating new* over-quota content is blocked. VIP gating narrows creation (e.g., advanced column types 21/24/25/26 are VIP-only to *create*, but viewable/editable by everyone), never locks existing data.

## Backup & Restore

### Backup Package (整机备份包)
The zip artifact of a full-app backup: per-table `schema/<table>.sql` (DROP+SHOW CREATE TABLE) + `data/<table>.sql` (row-by-row INSERT) + `files/` (upload/avatar/import directories) + `manifest.json` (packageVersion, schema fingerprint, table list with row counts, file stats). The fingerprint hashes table name + column names + types + precision, and restore rejects on mismatch (version-mismatch guard), with an empty-current-database exemption (fresh-environment migration). `QRTZ_` tables are excluded on export and fail-closed on restore. Slots under the dedicated backupPath keep exactly one `backup.zip` and one `snapshot.zip` (separate slots so a backup cannot evict the recovery point).

### Snapshot Replay (快照回放)
The failure-recovery mechanism replacing DB-transaction rollback for full restores — MySQL DDL (DROP/CREATE) implicitly commits, so a single-transaction restore is mechanically impossible. Before execution, a restore-time snapshot is generated; on any execution failure the snapshot is replayed. Replay is a restricted internal path, NOT "run restore again": it is exempt from fingerprint check (a half-restored DB never matches), snapshot generation (must not overwrite the recovery point with a corrupted DB), and confirmed gating — while retaining zip-extraction guards and the SQL whitelist. Replay failure sets the RESTORE_INCONSISTENT flag (backup is refused; restore of the snapshot package goes through the fingerprint-exempt self-healing channel) and never recurses. A `restore-in-progress.marker` written between snapshot and SQL execution enables automatic replay on next startup after a crash.

### Trigger-Level Write Lock (触发级写锁)
The in-process mutual-exclusion mechanism (`BackupLockUtil`, a static AtomicBoolean) held during backup/restore execution. Consumer checks are explicitly embedded at the head of ~37 write entry points (imports, agent write operations, removeAllData, note recovery/sort/template, uploads, avatar) rather than via AOP — explicit calls are visible per-entry and immune to self-invocation bypassing the proxy. `backup()` is split into a lock-checking thin shell plus a lock-free `exportInternal()` so restore's internal snapshot generation does not deadlock against the lock it already holds. Single-instance assumption: the lock does not span processes.
