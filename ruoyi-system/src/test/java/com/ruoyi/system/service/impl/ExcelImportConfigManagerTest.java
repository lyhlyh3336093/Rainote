package com.ruoyi.system.service.impl;

import java.util.Map;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.mockito.Mockito;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.util.unit.DataSize;

import com.ruoyi.common.exception.ServiceException;
import com.ruoyi.system.config.ExcelImportProperties;
import com.ruoyi.system.domain.SysConfig;
import com.ruoyi.system.mapper.SysConfigMapper;
import com.ruoyi.system.service.ISysConfigService;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * {@link ExcelImportConfigManager} 单测：sys_config 加载/保存路径、校验边界、
 * 运行时回写 ExcelImportProperties 的生效性。
 *
 * @author ruoyi
 */
class ExcelImportConfigManagerTest
{
    private ExcelImportProperties properties;

    private ISysConfigService configService;

    private SysConfigMapper configMapper;

    private ExcelImportConfigManager manager;

    @BeforeEach
    void setUp()
    {
        properties = new ExcelImportProperties();
        configService = Mockito.mock(ISysConfigService.class);
        configMapper = Mockito.mock(SysConfigMapper.class);

        manager = new ExcelImportConfigManager();
        ReflectionTestUtils.setField(manager, "properties", properties);
        ReflectionTestUtils.setField(manager, "configService", configService);
        ReflectionTestUtils.setField(manager, "configMapper", configMapper);
        ReflectionTestUtils.setField(manager, "multipartMaxFileSize", "");
    }

    /** 无持久化值时 getConfig 回显 bean 默认值合成文案（10MB / 50000） */
    @Test
    void getConfigWithoutDbValuesFallsBackToBeanDefaults()
    {
        Map<String, Object> config = manager.getConfig();
        assertEquals("10MB", config.get("maxFileSize"));
        assertEquals(properties.getMaxFileSizeBytes(), config.get("maxFileSizeBytes"));
        assertEquals("50000", config.get("maxRows"));
    }

    /** 启动加载：sys_config 有值时覆盖 bean（11MB / 60000） */
    @Test
    void loadFromDbAppliesPersistedValues()
    {
        when(configService.selectConfigByKey(ExcelImportConfigManager.CONFIG_KEY_MAX_FILE_SIZE)).thenReturn("11MB");
        when(configService.selectConfigByKey(ExcelImportConfigManager.CONFIG_KEY_MAX_ROWS)).thenReturn("60000");

        manager.loadFromDb();

        assertEquals(DataSize.ofMegabytes(11).toBytes(), properties.getMaxFileSizeBytes());
        assertEquals(60000, properties.getMaxRows());
        Map<String, Object> config = manager.getConfig();
        assertEquals("11MB", config.get("maxFileSize"));
        assertEquals("60000", config.get("maxRows"));
    }

    /** 启动加载：持久化值格式非法时整体回落默认（不阻断启动） */
    @Test
    void loadFromDbToleratesInvalidPersistedValue()
    {
        when(configService.selectConfigByKey(ExcelImportConfigManager.CONFIG_KEY_MAX_FILE_SIZE)).thenReturn("abc");
        when(configService.selectConfigByKey(ExcelImportConfigManager.CONFIG_KEY_MAX_ROWS)).thenReturn("60000");

        manager.loadFromDb();

        assertEquals(DataSize.ofMegabytes(10).toBytes(), properties.getMaxFileSizeBytes());
        Map<String, Object> config = manager.getConfig();
        assertEquals("10MB", config.get("maxFileSize"));
        assertEquals("60000", config.get("maxRows"));
    }

    /** 保存：sys_config 键缺失 → insertConfig（内置 Y 型），bean 实时回写生效 */
    @Test
    void updateConfigInsertsWhenKeyMissing()
    {
        when(configMapper.selectConfig(any(SysConfig.class))).thenReturn(null);

        manager.updateConfig("20MB", 80000L);

        ArgumentCaptor<SysConfig> captor = ArgumentCaptor.forClass(SysConfig.class);
        verify(configService, Mockito.times(2)).insertConfig(captor.capture());
        verify(configService, never()).updateConfig(any(SysConfig.class));
        assertTrue(captor.getAllValues().stream()
                .anyMatch(c -> ExcelImportConfigManager.CONFIG_KEY_MAX_FILE_SIZE.equals(c.getConfigKey())
                        && "20MB".equals(c.getConfigValue()) && "Y".equals(c.getConfigType())));
        assertTrue(captor.getAllValues().stream()
                .anyMatch(c -> ExcelImportConfigManager.CONFIG_KEY_MAX_ROWS.equals(c.getConfigKey())
                        && "80000".equals(c.getConfigValue())));

        assertEquals(DataSize.ofMegabytes(20).toBytes(), properties.getMaxFileSizeBytes());
        assertEquals(80000, properties.getMaxRows());
        assertEquals("20MB", manager.getConfig().get("maxFileSize"));
    }

    /** 保存：sys_config 键已存在 → updateConfig（携带 configId，缓存同步刷新） */
    @Test
    void updateConfigUpdatesWhenKeyExists()
    {
        SysConfig existing = new SysConfig();
        existing.setConfigId(42L);
        existing.setConfigKey(ExcelImportConfigManager.CONFIG_KEY_MAX_FILE_SIZE);
        existing.setConfigValue("10MB");
        when(configMapper.selectConfig(any(SysConfig.class))).thenReturn(existing);

        manager.updateConfig("15MB", 60000L);

        ArgumentCaptor<SysConfig> captor = ArgumentCaptor.forClass(SysConfig.class);
        verify(configService).updateConfig(captor.capture());
        verify(configService, Mockito.times(1)).insertConfig(any(SysConfig.class));
        assertEquals(42L, captor.getValue().getConfigId());
        assertEquals("15MB", captor.getValue().getConfigValue());
        assertEquals(DataSize.ofMegabytes(15).toBytes(), properties.getMaxFileSizeBytes());
    }

    /** 校验：大小格式非法 → 拒绝且零写入 */
    @Test
    void updateConfigRejectsInvalidSizeFormat()
    {
        assertThrows(ServiceException.class, () -> manager.updateConfig("abc", 50000L));
        assertThrows(ServiceException.class, () -> manager.updateConfig("  ", 50000L));
        assertThrows(ServiceException.class, () -> manager.updateConfig(null, 50000L));
        verify(configService, never()).insertConfig(any(SysConfig.class));
        verify(configService, never()).updateConfig(any(SysConfig.class));
        assertEquals(DataSize.ofMegabytes(10).toBytes(), properties.getMaxFileSizeBytes());
    }

    /** 校验：行数越界/非法 → 拒绝且零写入 */
    @Test
    void updateConfigRejectsInvalidRows()
    {
        assertThrows(ServiceException.class, () -> manager.updateConfig("10MB", 0L));
        assertThrows(ServiceException.class, () -> manager.updateConfig("10MB", 1_000_001L));
        assertThrows(ServiceException.class, () -> manager.updateConfig("10MB", null));
        verify(configService, never()).insertConfig(any(SysConfig.class));
        assertEquals(50000, properties.getMaxRows());
    }

    /** 校验：超过 Spring multipart 上传上限 → 拒绝（提示先调大 multipart 配置） */
    @Test
    void updateConfigRejectsSizeBeyondMultipartLimit()
    {
        ReflectionTestUtils.setField(manager, "multipartMaxFileSize", "100MB");

        ServiceException exception = assertThrows(ServiceException.class,
                () -> manager.updateConfig("1GB", 50000L));
        assertTrue(exception.getMessage().contains("multipart"));
        verify(configService, never()).insertConfig(any(SysConfig.class));
    }

    /** 校验：恰等于 multipart 上传上限 → 放行（边界） */
    @Test
    void updateConfigAcceptsSizeEqualToMultipartLimit()
    {
        long limit = 1024L * 1024 * 100;
        ReflectionTestUtils.setField(manager, "multipartMaxFileSize", "100MB");
        when(configMapper.selectConfig(any(SysConfig.class))).thenReturn(null);

        manager.updateConfig("100MB", 50000L);

        verify(configService, Mockito.times(2)).insertConfig(any(SysConfig.class));
        assertEquals(limit, properties.getMaxFileSizeBytes());
    }

    /** 校验：行数合法区间边界（1 与 100 万）放行 */
    @Test
    void updateConfigAcceptsRowsBoundaryValues()
    {
        when(configMapper.selectConfig(any(SysConfig.class))).thenReturn(null);

        manager.updateConfig("10MB", 1L);
        assertEquals(1, properties.getMaxRows());

        manager.updateConfig("10MB", 1_000_000L);
        assertEquals(1_000_000, properties.getMaxRows());
        verify(configService, Mockito.times(4)).insertConfig(any(SysConfig.class));
    }

    /** 保存成功路径中 selectConfig 按键查询（配置键正确传递） */
    @Test
    void updateConfigQueriesMapperWithExactKeys()
    {
        when(configMapper.selectConfig(any(SysConfig.class))).thenReturn(null);

        manager.updateConfig("20MB", 80000L);

        ArgumentCaptor<SysConfig> captor = ArgumentCaptor.forClass(SysConfig.class);
        verify(configMapper, Mockito.times(2)).selectConfig(captor.capture());
        assertTrue(captor.getAllValues().stream()
                .anyMatch(c -> ExcelImportConfigManager.CONFIG_KEY_MAX_FILE_SIZE.equals(c.getConfigKey())));
        assertTrue(captor.getAllValues().stream()
                .anyMatch(c -> ExcelImportConfigManager.CONFIG_KEY_MAX_ROWS.equals(c.getConfigKey())));
    }
}
