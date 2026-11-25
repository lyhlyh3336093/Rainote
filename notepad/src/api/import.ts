/**
 * 多维表格导入 API
 * <p>
 * 封装后端 /system/dwtable/importData、/system/dwtable/precheckExcelImport、
 * /system/dwtable/importExcelData multipart 端点。
 * 成功返回 HTTP 200 + {"code":200,"data":{...}}，
 * 失败（ServiceException / 限流 / 解析失败）返回 HTTP 200 + {"code":500,"msg":"..."}
 * （RuoYi 全局异常处理），与导出端一致用原生 fetch。
 * 参考实现：notepad/src/api/export.ts（baseUrl 与 token 模式）。
 */
import useCookie from '../hooks/useCookie';
import { API_BASE } from '../config/api';

const cookie = useCookie;
const baseUrl = API_BASE;

export interface ImportDwtableParams {
    /** 多维表格归属笔记 id（NoteDwtable.noteId） */
    noteId: string | number;
    /** 目标数据表 id */
    dwtableId: string | number;
    /** 上传的 .sql / .zip 文件 */
    file: File;
}

/** Excel 导入两阶段共用参数（预检与导入同一文件，KTD5 文件同一性） */
export interface ExcelImportRequestParams {
    /** 多维表格归属笔记 id（NoteDwtable.noteId） */
    noteId: string | number;
    /** 目标数据表 id */
    dwtableId: string | number;
    /** 上传的 .xlsx 文件 */
    file: File;
}

/** 阶段二补参 JSON 的文件指纹（预检响应回传，KTD5 文件同一性比对） */
export interface ExcelFileFingerprint {
    /** 文件字节数 */
    size: number;
    /** 文件内容 MD5（32 位小写十六进制） */
    md5: string;
}

/** 关联列未命中名（名字 + 出现行号集，KTD7 选择器分组口径） */
export interface ExcelMissName {
    /** 未命中的记录名（单元格文本整串或逗号拆分后的名字） */
    name: string;
    /** 该名字出现的行号集（Excel 行号） */
    rowNumbers: number[] | null;
}

/** 缺参项（一个列一条，kind 区分缺值/类型违规/关联未命中；替换式语义下缺列/关联缺列已消失） */
export interface ExcelMissingParam {
    /** 列 id */
    columnId: number;
    /** 列名 */
    columnName: string;
    /** 列类型（1 文本/2 数字/3 单选/4 多选/5 日期/7 复选框/18 单向关联/21 双向关联） */
    columnType: number | null;
    /** 缺参类型 */
    kind: '缺值' | '类型违规' | '关联未命中';
    /** 受影响行号集（缺值/类型违规时填写） */
    rowNumbers: number[] | null;
    /** 受影响总行数 */
    totalRows: number | null;
    /** 违规原因（类型违规时填写） */
    reason: string | null;
    /** 未命中名清单（关联未命中时填写） */
    missNames: ExcelMissName[] | null;
}

/** 歧义项（同名多记录，预选 sort 靠前，R14/KTD7） */
export interface ExcelAmbiguityItem {
    /** 关联列 id */
    columnId: number;
    /** 关联列名 */
    columnName: string;
    /** 歧义记录名 */
    name: string;
    /** 候选记录数（同名记录条数） */
    candidateCount: number;
    /** 预选记录 id（sort 最靠前的同名记录） */
    preselectedRecordId: number | null;
}

/** 默认值填充项（R10：有默认值的列不进缺参弹框） */
export interface ExcelDefaultValueFill {
    /** 列 id */
    columnId: number;
    /** 列名 */
    columnName: string;
    /** 默认值（显示值） */
    defaultValue: string;
    /** 将填充的行数 */
    rowCount: number;
}

/** 新选项创建项（R19：单选/多选未命中选项自动追加） */
export interface ExcelNewOption {
    /** 列 id */
    columnId: number;
    /** 列名 */
    columnName: string;
    /** 未命中的选项文本 */
    optionText: string;
    /** 出现次数 */
    occurrences: number;
}

/** 对称写入跨表影响项（R11/R16） */
export interface ExcelSymmetricWriteImpact {
    /** 被关联表名 */
    tableName: string;
    /** 将修改的被关联表记录数 */
    affectedRecordCount: number;
}

/** 跳过的表头（R5/R6） */
export interface ExcelSkippedHeader {
    /** 表头名 */
    headerName: string;
    /** 跳过原因（中文） */
    reason: string;
}

/** 选择器候选记录 */
export interface ExcelRecordCandidate {
    /** 被关联表记录 id */
    recordId: number;
    /** 被关联表记录名 */
    name: string;
}

/** 关联列选择器候选（一个映射到的 18/21 关联列一条，KTD7 内嵌数据源） */
export interface ExcelRelationCandidates {
    /** 关联列 id */
    columnId: number;
    /** 候选记录清单（按 sort 升序前 100 条，已过归属校验） */
    candidates: ExcelRecordCandidate[] | null;
}

/** 将被删除的列（替换式导入影响面） */
export interface ExcelDeletedColumnInfo {
    /** 列 id */
    columnId: number;
    /** 列名 */
    columnName: string;
    /** 列类型 */
    columnType: number | null;
    /** 21 双向关联列：其在被关联表中的配对列将被级联删除 */
    cascadeDeletesPairedColumn: boolean;
}

/** 将重指向的关联列（他表指向本表旧记录的入链，导入后按"旧 item→新 item"映射三字段精准重写） */
export interface ExcelRepointedLinkColumn {
    /** 入链所在表名 */
    tableName: string;
    /** 入链列名 */
    columnName: string;
    /** 入链列 id */
    columnId: number;
    /** 涉及单元格数（含至少一个将重指向条目的入链单元格数） */
    affectedCellCount: number;
    /** 将重指向的条目数（多值单元格按条目计数） */
    repointedEntryCount: number;
}

/** 将单元格级清空并报告的入链条目（目标记录未出现在导入文件/互指声明消失，不阻断导入） */
export interface ExcelWillClearLinkEntry {
    /** 入链所在表名 */
    tableName: string;
    /** 入链列名 */
    columnName: string;
    /** 被清空条目指向的本表旧记录名 */
    recordName: string;
    /** 清空原因（中文） */
    reason: string;
}

/** 链接解析失败条目（21/25 列 `_ID` 未命中且名称歧义/未命中；与缺参并列阻断，修正文件后重试） */
export interface ExcelLinkFailure {
    /** 链接列 id */
    columnId: number;
    /** 链接列名（重指向歧义为"他表表名.列名"复合定位） */
    columnName: string;
    /** 失败条目所在 Excel 物理行号（重指向歧义无行号语义，为 0） */
    rowNumber: number;
    /** 失败条目文本 */
    entryText: string;
    /** 失败原因（中文） */
    reason: string;
    /** 容错命中说明（各级尝试的命中数与来源，供修正参考） */
    explanation: string | null;
}

/** 待建双向链接列的候选目标表（预检原样返回库内全部数据表，前端下拉渲染） */
export interface ExcelCandidateTable {
    /** 数据表 id */
    id: number;
    /** 数据表名 */
    name: string;
}

/** 待建双向链接列（`X_文本`+`X_ID` 成对出现且目标表无名为 X 的 18/21/25 列，不再静默建普通文本列） */
export interface ExcelPendingLinkColumn {
    /** 裸名 X（待建的本表双向链接列名，亦为确认请求 assignments 的 headerName 匹配键） */
    headerName: string;
    /** 文本值来源表头（`X_文本`） */
    textHeader: string;
    /** ID 锚点来源表头（`X_ID`） */
    idHeader: string;
    /** 建议配对列名（自动派生"X的双向链接"，与原生创建路径一致不提供改名） */
    suggestedPairedName: string;
    /** 候选目标表全列表 */
    candidateTables: ExcelCandidateTable[];
}

/** 替换式导入影响面（删除类/跨表入链影响字段任一非空/非零 → 必须弹框确认后才执行导入） */
export interface ExcelReplaceImpact {
    /** 将被删除的现有数据行数（目标表全部记录） */
    deletedRowCount: number;
    /** 将被删除的列（非系统列且不被任何 Excel 表头引用） */
    deletedColumns: ExcelDeletedColumnInfo[];
    /** 将新建的列名（Excel 独有表头 → 纯文本列，同名去重） */
    newColumnNames: string[];
    /** 将重指向的关联列（kept 21 配对列 + 指向本表的 18 列，重指向口径） */
    repointedLinkColumns: ExcelRepointedLinkColumn[];
    /** 将单元格级清空并报告的入链条目（目标未保留/互指声明消失） */
    willClearLinkEntries: ExcelWillClearLinkEntry[];
    /** 匹配到隐藏列将取消隐藏（isShow 1→0）并导入数据的列名 */
    unhiddenColumnNames: string[];
}

/** Excel 导入预检结果（阶段一，R9/R11，替换式语义，对齐后端 ExcelImportPrecheckResult） */
export interface ExcelImportPrecheckResult {
    /** 文件指纹（size + md5） */
    fileFingerprint: ExcelFileFingerprint;
    /** 缺参项清单（缺值/类型违规/关联未命中；表头未映射一律新建列/删列，缺列类已消失） */
    missingParams: ExcelMissingParam[];
    /** 歧义项清单 */
    ambiguityItems: ExcelAmbiguityItem[];
    /** 默认值填充项清单 */
    defaultValueFills: ExcelDefaultValueFill[];
    /** 新选项创建项清单 */
    newOptions: ExcelNewOption[];
    /** 对称写入跨表影响清单 */
    symmetricWriteImpact: ExcelSymmetricWriteImpact[];
    /** 忽略的 sheet 名清单 */
    ignoredSheets: string[];
    /** 跳过的表头清单 */
    skippedHeaders: ExcelSkippedHeader[];
    /** 关联列选择器候选清单 */
    relationCandidates: ExcelRelationCandidates[];
    /** 链接解析失败清单（21/25 列强失败，与缺参并列阻断，确认导入前零写入） */
    linkFailures: ExcelLinkFailure[];
    /** 替换式导入影响面 */
    replaceImpact: ExcelReplaceImpact;
    /** 待建双向链接列清单（`X_文本`+`X_ID` 成对且目标表无此列；非空即阻断，须逐列赋值目标表或跳过后方可确认导入） */
    pendingLinkColumns: ExcelPendingLinkColumn[];
    /** 是否存在阻断性问题（缺参/歧义/链接失败/待建链接列任一非空） */
    hasBlockingIssues: boolean;
}

/** 阶段二补参 JSON（对齐后端 ExcelImportParams 契约，KTD5） */
export interface ExcelImportParamsPayload {
    /** 预检响应返回的文件指纹 */
    fileFingerprint: ExcelFileFingerprint;
    /** 预检基线（反向漂移 fail-fast 比对基线） */
    precheckBaseline: {
        /** 预检时缺参列名（缺值/类型违规/关联未命中涉及的列） */
        missingColumns: string[];
        /** 预检时全部未命中名（键=列名+名） */
        missNames: { columnName: string; name: string }[];
        /** 预检时歧义项（键=列名+名，含预选记录 id） */
        ambiguity: { columnName: string; name: string; preselectedRecordId: number | null }[];
        /** 预检时将被删除的列名（阶段二出现基线之外的删除列即漂移拒绝） */
        replaceDeletedColumns: string[];
        /** 预检时将新建的列名（信息性基线） */
        replaceNewColumns: string[];
    };
    /** 基础列/违规列统一补值：键=列名，值=统一值（可为空串=显式补空） */
    columnValues: Record<string, string>;
    /** 关联列逐值选择：每个（列名+未命中名/歧义名）一条，recordId=null 表示显式留空 */
    relationSelections: { columnName: string; name: string; recordId: number | null }[];
    /** 待建双向链接列赋值：每个 pendingLinkColumn 一条（headerName=裸名 X；link=建列 targetTableId 必填，skip=按文本列导入） */
    linkColumnAssignments: { headerName: string; targetTableId: number | null; action: 'link' | 'skip' }[];
}

/**
 * Excel 导入限制（GET /system/dwtable/excelImportLimits 下发，前端上传预检用，
 * 与后端 excel.import 配置同一来源，避免前后端各自硬编码漂移）
 */
export interface ExcelImportLimits {
    /** 单文件大小上限（字节） */
    maxFileSizeBytes: number;
    /** 文件大小上限展示文案（如 10MB） */
    maxFileSizeDisplay: string;
    /** 单表行数上限（含表头行） */
    maxRows: number;
}

/** 模块级缓存：限制在运行期内不变，取一次即可 */
let cachedLimits: ExcelImportLimits | null = null;

/**
 * 获取 Excel 导入限制（模块级缓存）。
 * 请求失败回退到缺省值（10MB / 50000 行，与后端默认配置一致），保证上传预检不因该接口异常被阻塞。
 */
export async function getExcelImportLimits(): Promise<ExcelImportLimits> {
    if (cachedLimits) return cachedLimits;
    const fallback: ExcelImportLimits = {
        maxFileSizeBytes: 10 * 1024 * 1024,
        maxFileSizeDisplay: '10MB',
        maxRows: 50000,
    };
    try {
        const token = cookie.get('token');
        const response = await fetch(`${baseUrl}/system/dwtable/excelImportLimits`, {
            headers: { Authorization: token },
            credentials: 'include',
        });
        if (response.ok) {
            const body = await response.json().catch(() => null);
            const data = body?.data;
            if (data && typeof data.maxFileSizeBytes === 'number' && data.maxFileSizeBytes > 0) {
                cachedLimits = {
                    maxFileSizeBytes: data.maxFileSizeBytes,
                    maxFileSizeDisplay: data.maxFileSizeDisplay || fallback.maxFileSizeDisplay,
                    maxRows:
                        typeof data.maxRows === 'number' && data.maxRows > 0 ? data.maxRows : fallback.maxRows,
                };
                return cachedLimits;
            }
        }
    } catch {
        // 忽略网络/解析异常，走回退缺省值
    }
    return fallback;
}

/**
 * 导入 .sql / .zip 到目标多维表格。
 *
 * @param params noteId / dwtableId / file
 * @param options.timeoutMs 可选，默认 600000（10 分钟——大表导入远超常规请求时长，
 *   过短的超时只会在服务端事务仍在执行时让前端提前放弃）
 * @returns 成功导入的记录数
 * @throws Error 失败时抛出，message 为后端中文 msg 或网络异常提示
 */
export async function importDwtable(
    params: ImportDwtableParams,
    options?: { timeoutMs?: number },
): Promise<number> {
    const { noteId, dwtableId, file } = params;
    const token = cookie.get('token');
    const timeoutMs = options?.timeoutMs ?? 600000;
    const controller = new AbortController();
    const timer = setTimeout(() => controller.abort(), timeoutMs);

    const formData = new FormData();
    formData.append('noteId', `${noteId}`);
    formData.append('dwtableId', `${dwtableId}`);
    formData.append('file', file);

    let response: Response;
    try {
        response = await fetch(`${baseUrl}/system/dwtable/importData`, {
            method: 'POST',
            // FormData 模式下浏览器自动携带 multipart/form-data boundary，勿手动设置 Content-Type
            headers: {
                'Authorization': token,
            },
            credentials: 'include',
            body: formData,
            signal: controller.signal,
        });
    } catch (e: any) {
        // 导入为纯追加、无幂等键：超时只代表前端放弃等待，服务端事务可能仍在执行并最终成功提交，
        // 此时立即重试会造成整批重复导入——文案必须引导先确认结果而非重发
        if (e?.name === 'AbortError') {
            throw new Error('导入仍在后台执行中，请稍后刷新表格确认结果；请勿立即重新导入，否则可能造成数据重复');
        }
        throw new Error('网络异常，请稍后重试');
    } finally {
        clearTimeout(timer);
    }

    if (!response.ok) {
        throw new Error(`导入失败：HTTP ${response.status}`);
    }

    const body = await response.json().catch(() => ({} as any));
    if (body?.code !== 200) {
        throw new Error(body?.msg || `导入失败（code=${body?.code}）`);
    }
    const recordCount = body?.data?.recordCount;
    return typeof recordCount === 'number' ? recordCount : 0;
}

/**
 * Excel 导入阶段一：预检（不写库，R9）。
 *
 * @param params noteId / dwtableId / file
 * @param options.timeoutMs 可选，默认 600000（与 importDwtable 一致——预检含全量文本匹配）
 * @returns 预检结果清单（缺参/歧义/影响面/候选/文件指纹）
 * @throws Error 失败时抛出，message 为后端中文 msg 或网络异常提示
 */
export async function precheckExcelImport(
    params: ExcelImportRequestParams,
    options?: { timeoutMs?: number },
): Promise<ExcelImportPrecheckResult> {
    const { noteId, dwtableId, file } = params;
    const token = cookie.get('token');
    const timeoutMs = options?.timeoutMs ?? 600000;
    const controller = new AbortController();
    const timer = setTimeout(() => controller.abort(), timeoutMs);

    const formData = new FormData();
    formData.append('noteId', `${noteId}`);
    formData.append('dwtableId', `${dwtableId}`);
    formData.append('file', file);

    let response: Response;
    try {
        response = await fetch(`${baseUrl}/system/dwtable/precheckExcelImport`, {
            method: 'POST',
            headers: {
                'Authorization': token,
            },
            credentials: 'include',
            body: formData,
            signal: controller.signal,
        });
    } catch (e: any) {
        if (e?.name === 'AbortError') {
            throw new Error('预检超时，请稍后重试');
        }
        throw new Error('网络异常，请稍后重试');
    } finally {
        clearTimeout(timer);
    }

    if (!response.ok) {
        throw new Error(`预检失败：HTTP ${response.status}`);
    }

    const body = await response.json().catch(() => ({} as any));
    if (body?.code !== 200) {
        throw new Error(body?.msg || `预检失败（code=${body?.code}）`);
    }
    return body?.data as ExcelImportPrecheckResult;
}

/**
 * Excel 导入阶段二：携带补参 JSON 单事务写入（KTD5）。
 *
 * @param params noteId / dwtableId / file（须与预检同一文件，指纹校验）
 * @param payload 补参 JSON（文件指纹 + 预检基线 + 基础列统一值 + 关联列逐值选择）
 * @param options.timeoutMs 可选，默认 600000
 * @returns 成功导入的记录数
 * @throws Error 失败时抛出（含"数据已变化，请重新预检"），message 为后端中文 msg
 */
export async function importExcelData(
    params: ExcelImportRequestParams,
    payload: ExcelImportParamsPayload,
    options?: { timeoutMs?: number },
): Promise<number> {
    const { noteId, dwtableId, file } = params;
    const token = cookie.get('token');
    const timeoutMs = options?.timeoutMs ?? 600000;
    const controller = new AbortController();
    const timer = setTimeout(() => controller.abort(), timeoutMs);

    const formData = new FormData();
    formData.append('noteId', `${noteId}`);
    formData.append('dwtableId', `${dwtableId}`);
    formData.append('file', file);
    formData.append('params', JSON.stringify(payload));

    let response: Response;
    try {
        response = await fetch(`${baseUrl}/system/dwtable/importExcelData`, {
            method: 'POST',
            headers: {
                'Authorization': token,
            },
            credentials: 'include',
            body: formData,
            signal: controller.signal,
        });
    } catch (e: any) {
        // Excel 导入为替换式、无幂等键：超时只代表前端放弃等待，服务端事务可能仍在执行并最终成功提交
        //（表数据已被替换），此时立即重试会造成对已替换结果的二次替换——文案必须引导先确认结果而非重发
        if (e?.name === 'AbortError') {
            throw new Error('导入仍在后台执行中，请稍后刷新表格确认结果；请勿在结果确认前重新导入，以免二次替换数据');
        }
        throw new Error('网络异常，请稍后重试');
    } finally {
        clearTimeout(timer);
    }

    if (!response.ok) {
        throw new Error(`导入失败：HTTP ${response.status}`);
    }

    const body = await response.json().catch(() => ({} as any));
    if (body?.code !== 200) {
        throw new Error(body?.msg || `导入失败（code=${body?.code}）`);
    }
    const recordCount = body?.data?.recordCount;
    return typeof recordCount === 'number' ? recordCount : 0;
}
