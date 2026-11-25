package com.ruoyi.system.config;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.stereotype.Component;
import org.springframework.util.unit.DataSize;

/**
 * 多维表格 Excel 导入限制配置
 * 读取 application.yml 中 prefix="excel.import" 的配置块，
 * 替代 {@code ExcelWorkbookReader} 的 10MB / 50000 行硬编码上限。
 *
 * @author ruoyi
 */
@Component
@ConfigurationProperties(prefix = "excel.import")
public class ExcelImportProperties
{
    /** 单个导入文件大小上限（支持 10MB / 512KB 等写法，默认 10MB） */
    private DataSize maxFileSize = DataSize.ofMegabytes(10);

    /** 单工作表行数上限（含表头行，默认 50000） */
    private int maxRows = 50000;

    public DataSize getMaxFileSize()
    {
        return maxFileSize;
    }

    public void setMaxFileSize(DataSize maxFileSize)
    {
        this.maxFileSize = maxFileSize;
    }

    public int getMaxRows()
    {
        return maxRows;
    }

    public void setMaxRows(int maxRows)
    {
        this.maxRows = maxRows;
    }

    /** 文件大小上限（字节），供大小比对处直接使用 */
    public long getMaxFileSizeBytes()
    {
        return maxFileSize.toBytes();
    }
}
