package com.ruoyi.system.service.impl;

import javax.annotation.PostConstruct;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;
import org.springframework.util.unit.DataSize;

import com.ruoyi.common.exception.ServiceException;
import com.ruoyi.system.config.ExcelImportProperties;
import com.ruoyi.system.domain.SysConfig;
import com.ruoyi.system.mapper.SysConfigMapper;
import com.ruoyi.system.service.ISysConfigService;

/**
 * Excel 导入限制配置管理器（excel.import 运行时读写入口）。
 * <p>
 * 职责：把 excel.import.maxFileSize / maxRows 的当前值持久化到 sys_config
 * （键名 {@link #CONFIG_KEY_MAX_FILE_SIZE} / {@link #CONFIG_KEY_MAX_ROWS}），
 * 并实时回写到 {@link ExcelImportProperties} 单例（导入链路逐次读取，改完即生效，无需重启）：
 * <ul>
 * <li>启动时（{@link #loadFromDb()}）以 sys_config 值覆盖 application.yml 默认值，
 *     任一键缺失/解析失败回落 bean 默认并告警，不阻断启动；</li>
 * <li>保存时先校验（格式/正数/不超过 Spring multipart 上传上限），后经
 *     {@link ISysConfigService} 落库（自带 Redis 参数缓存刷新），最后回写 bean；</li>
 * <li>展示文案镜像字段（{@code maxFileSizeText}）保持原输入串（如 "10MB"），
 *     页面回显不失真。</li>
 * </ul>
 *
 * @author ruoyi
 */
@Component
public class ExcelImportConfigManager
{
    private static final Logger log = LoggerFactory.getLogger(ExcelImportConfigManager.class);

    /** sys_config 参数键：单文件大小上限（值形如 10MB / 512KB / 1GB） */
    public static final String CONFIG_KEY_MAX_FILE_SIZE = "excel.import.maxFileSize";

    /** sys_config 参数键：单工作表行数上限（含表头行，纯数字） */
    public static final String CONFIG_KEY_MAX_ROWS = "excel.import.maxRows";

    /** 行数上限合法区间：1 ~ 100 万（内存上界另由单元格总数常量兜底） */
    private static final long MAX_ROWS_LOWER_BOUND = 1L;
    private static final long MAX_ROWS_UPPER_BOUND = 1_000_000L;

    @Autowired
    private ExcelImportProperties properties;

    @Autowired
    private ISysConfigService configService;

    @Autowired
    private SysConfigMapper configMapper;

    /** Spring multipart 上传上限（校验 excel.import.maxFileSize 不得超它），取不到时为 null 不校验 */
    @Value("${spring.servlet.multipart.max-file-size:}")
    private String multipartMaxFileSize;

    /** 当前生效的文件大小上限原串（页面回显用，保持输入形态如 "10MB"） */
    private String maxFileSizeText;

    /** 当前生效的行数上限原串（页面回显用） */
    private String maxRowsText;

    /**
     * 启动时以 sys_config 持久化值覆盖 bean 默认值；异常仅告警不阻断启动（回落 yml 默认）。
     */
    @PostConstruct
    public void loadFromDb()
    {
        try
        {
            String sizeText = readConfig(CONFIG_KEY_MAX_FILE_SIZE);
            String rowsText = readConfig(CONFIG_KEY_MAX_ROWS);
            if (sizeText != null)
            {
                DataSize size = parseMaxFileSize(sizeText);
                properties.setMaxFileSize(size);
                maxFileSizeText = sizeText.trim();
            }
            if (rowsText != null)
            {
                long rows = parseMaxRows(rowsText);
                properties.setMaxRows((int) rows);
                maxRowsText = rowsText.trim();
            }
            log.info("[EXCEL-IMPORT-CONFIG] 已加载持久化导入限制：maxFileSize={}, maxRows={}",
                    getEffectiveMaxFileSizeText(), getEffectiveMaxRowsText());
        }
        catch (Exception e)
        {
            log.warn("[EXCEL-IMPORT-CONFIG] 加载持久化导入限制失败，回落 application.yml 默认值：{}", e.getMessage());
        }
    }

    /**
     * 当前生效配置快照（页面回显）：原串 + 字节数 + 展示文案 + 行数 + multipart 上限参考。
     */
    public java.util.Map<String, Object> getConfig()
    {
        java.util.Map<String, Object> result = new java.util.LinkedHashMap<>();
        result.put("maxFileSize", getEffectiveMaxFileSizeText());
        result.put("maxFileSizeBytes", properties.getMaxFileSizeBytes());
        result.put("maxFileSizeDisplay", ExcelWorkbookReader.formatFileSize(properties.getMaxFileSizeBytes()));
        result.put("maxRows", getEffectiveMaxRowsText());
        if (multipartMaxFileSize != null && !multipartMaxFileSize.trim().isEmpty())
        {
            result.put("multipartMaxFileSizeDisplay",
                    ExcelWorkbookReader.formatFileSize(DataSize.parse(multipartMaxFileSize.trim()).toBytes()));
        }
        return result;
    }

    /**
     * 校验并保存新配置（先落库成功，再回写 bean——保存失败不影响现行值）。
     *
     * @param maxFileSizeText 文件大小上限（如 10MB / 512KB / 1GB）
     * @param maxRows         单工作表行数上限（含表头行）
     */
    public void updateConfig(String maxFileSizeText, Long maxRows)
    {
        DataSize size = parseMaxFileSize(maxFileSizeText);
        long rows = parseMaxRows(maxRows == null ? null : String.valueOf(maxRows));

        persistConfig(CONFIG_KEY_MAX_FILE_SIZE, "Excel导入文件大小上限", maxFileSizeText.trim());
        persistConfig(CONFIG_KEY_MAX_ROWS, "Excel导入单表行数上限", String.valueOf(rows));

        properties.setMaxFileSize(size);
        properties.setMaxRows((int) rows);
        this.maxFileSizeText = maxFileSizeText.trim();
        this.maxRowsText = String.valueOf(rows);
        log.info("[EXCEL-IMPORT-CONFIG] 导入限制已更新：maxFileSize={}, maxRows={}", this.maxFileSizeText, rows);
    }

    // ==================== 内部实现 ====================

    /** 读 sys_config 单键（经服务层走 Redis 缓存），空值/缺失返回 null */
    private String readConfig(String key)
    {
        String value = configService.selectConfigByKey(key);
        return (value == null || value.trim().isEmpty()) ? null : value.trim();
    }

    /** 校验文件大小上限：非空、DataSize 可解析、正数、不超过 multipart 上传上限 */
    private DataSize parseMaxFileSize(String text)
    {
        if (text == null || text.trim().isEmpty())
        {
            throw new ServiceException("文件大小上限不能为空（示例：10MB / 512KB / 1GB）");
        }
        DataSize size;
        try
        {
            size = DataSize.parse(text.trim());
        }
        catch (Exception e)
        {
            throw new ServiceException("文件大小上限格式不正确（" + text.trim() + "），示例：10MB / 512KB / 1GB");
        }
        if (size.toBytes() <= 0)
        {
            throw new ServiceException("文件大小上限必须为正数");
        }
        if (multipartMaxFileSize != null && !multipartMaxFileSize.trim().isEmpty())
        {
            long multipartMaxBytes;
            try
            {
                multipartMaxBytes = DataSize.parse(multipartMaxFileSize.trim()).toBytes();
            }
            catch (Exception e)
            {
                multipartMaxBytes = Long.MAX_VALUE;
            }
            if (size.toBytes() > multipartMaxBytes)
            {
                throw new ServiceException("文件大小上限超过 Spring multipart 上传上限 "
                        + ExcelWorkbookReader.formatFileSize(multipartMaxBytes)
                        + "，请先调大 spring.servlet.multipart.max-file-size");
            }
        }
        return size;
    }

    /** 校验行数上限：纯数字、1 ~ 100 万 */
    private long parseMaxRows(String text)
    {
        if (text == null || text.trim().isEmpty())
        {
            throw new ServiceException("行数上限不能为空");
        }
        long rows;
        try
        {
            rows = Long.parseLong(text.trim());
        }
        catch (Exception e)
        {
            throw new ServiceException("行数上限必须为整数（" + text.trim() + "）");
        }
        if (rows < MAX_ROWS_LOWER_BOUND || rows > MAX_ROWS_UPPER_BOUND)
        {
            throw new ServiceException("行数上限须在 " + MAX_ROWS_LOWER_BOUND + " ~ " + MAX_ROWS_UPPER_BOUND + " 之间");
        }
        return rows;
    }

    /** sys_config 单键落库：存在则更新（缓存同步刷新），缺失则新增内置参数（Y 型防误删） */
    private void persistConfig(String key, String configName, String value)
    {
        SysConfig query = new SysConfig();
        query.setConfigKey(key);
        SysConfig existing = configMapper.selectConfig(query);
        if (existing != null)
        {
            existing.setConfigValue(value);
            configService.updateConfig(existing);
        }
        else
        {
            SysConfig config = new SysConfig();
            config.setConfigName(configName);
            config.setConfigKey(key);
            config.setConfigValue(value);
            config.setConfigType("Y");
            configService.insertConfig(config);
        }
    }

    /** 回显原串：未初始化（无持久化值）时由 bean 默认值合成 */
    private String getEffectiveMaxFileSizeText()
    {
        return maxFileSizeText != null ? maxFileSizeText
                : ExcelWorkbookReader.formatFileSize(properties.getMaxFileSizeBytes());
    }

    /** 回显原串：未初始化（无持久化值）时由 bean 默认值合成 */
    private String getEffectiveMaxRowsText()
    {
        return maxRowsText != null ? maxRowsText : String.valueOf(properties.getMaxRows());
    }
}
