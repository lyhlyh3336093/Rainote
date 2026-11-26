package com.ruoyi.web.controller.system;

import java.util.Map;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import com.ruoyi.common.annotation.Log;
import com.ruoyi.common.core.controller.BaseController;
import com.ruoyi.common.core.domain.AjaxResult;
import com.ruoyi.common.enums.BusinessType;
import com.ruoyi.common.core.text.Convert;
import com.ruoyi.system.service.impl.ExcelImportConfigManager;

/**
 * Excel 导入限制配置Controller（管理端专属页读写入口）
 * <p>
 * 读/写 excel.import.maxFileSize 与 excel.import.maxRows（sys_config 持久化 +
 * 运行时回写 ExcelImportProperties，保存即生效无需重启）。
 * 终端用户的限制下发走既有的 GET /system/dwtable/excelImportLimits（登录即可读），
 * 本控制器面向管理端配置页，需 system:excelImport:* 权限。
 *
 * @author ruoyi
 */
@RestController
@RequestMapping("/system/excelImportConfig")
public class ExcelImportConfigController extends BaseController
{
    @Autowired
    private ExcelImportConfigManager excelImportConfigManager;

    /**
     * 获取 Excel 导入限制配置（页面回显）
     *
     * @return data.maxFileSize 原串（如 10MB）、data.maxFileSizeBytes 字节数、
     *         data.maxFileSizeDisplay 展示文案、data.maxRows 行数上限、
     *         data.multipartMaxFileSizeDisplay Spring multipart 上传上限参考（可能缺省）
     */
    @PreAuthorize("@ss.hasPermi('system:excelImport:query')")
    @GetMapping
    public AjaxResult getConfig()
    {
        return success(excelImportConfigManager.getConfig());
    }

    /**
     * 修改 Excel 导入限制配置（sys_config 落库 + 运行时生效）
     *
     * @param body maxFileSize 文件大小上限（如 10MB）；maxRows 单表行数上限（含表头行）
     * @return AjaxResult
     */
    @PreAuthorize("@ss.hasPermi('system:excelImport:edit')")
    @Log(title = "Excel导入限制配置", businessType = BusinessType.UPDATE)
    @PutMapping
    public AjaxResult updateConfig(@RequestBody Map<String, Object> body)
    {
        String maxFileSize = Convert.toStr(body.get("maxFileSize"));
        Long maxRows = Convert.toLong(body.get("maxRows"));
        excelImportConfigManager.updateConfig(maxFileSize, maxRows);
        return success();
    }
}
