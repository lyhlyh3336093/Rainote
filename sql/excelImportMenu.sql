-- =============================================
-- Excel 导入限制配置页（管理端）
-- 页面菜单挂载于父目录 2000（同 vipMenu.sql 等近期菜单惯例）
-- 权限点 system:excelImport:query / system:excelImport:edit
-- 含 sys_config 种子（幂等：已存在则跳过，值可随后在页面中修改）
-- =============================================

-- ---------------------------------------------
-- 1. 页面菜单（C 类型，component 对应 views/system/excelImport/index.vue）
-- ---------------------------------------------
insert into sys_menu (menu_name, parent_id, order_num, path, component, is_frame, is_cache, menu_type, visible, status, perms, icon, create_by, create_time, update_by, update_time, remark)
select 'Excel导入配置', '2000', '13', 'excelImport', 'system/excelImport/index', 1, 0, 'C', '0', '0', 'system:excelImport:query', 'excel', 'admin', sysdate(), '', null, '多维表格 Excel 导入限制配置菜单'
where not exists (select 1 from sys_menu where menu_name = 'Excel导入配置' and parent_id = 2000);

-- 幂等取菜单 id（重复执行本脚本时 insert 被跳过，LAST_INSERT_ID 会取到旧值，故按键查询）
SELECT @excelImportMenuId := menu_id FROM sys_menu WHERE menu_name = 'Excel导入配置' AND parent_id = 2000 LIMIT 1;

insert into sys_menu (menu_name, parent_id, order_num, path, component, is_frame, is_cache, menu_type, visible, status, perms, icon, create_by, create_time, update_by, update_time, remark)
select '限制保存', @excelImportMenuId, '1', '#', '', 1, 0, 'F', '0', '0', 'system:excelImport:edit', '#', 'admin', sysdate(), '', null, ''
where not exists (select 1 from sys_menu where perms = 'system:excelImport:edit');

-- ---------------------------------------------
-- 2. sys_config 持久化种子（页面保存时更新；启动时以本表值覆盖 application.yml 默认值）
-- ---------------------------------------------
insert into sys_config (config_name, config_key, config_value, config_type, create_by, create_time, update_by, update_time, remark)
select 'Excel导入文件大小上限', 'excel.import.maxFileSize', '10MB', 'Y', 'admin', sysdate(), '', null, '多维表格 Excel 导入单文件大小上限，支持 10MB / 512KB / 1GB 等写法；不得超过 spring.servlet.multipart.max-file-size'
where not exists (select 1 from sys_config where config_key = 'excel.import.maxFileSize');

insert into sys_config (config_name, config_key, config_value, config_type, create_by, create_time, update_by, update_time, remark)
select 'Excel导入单表行数上限', 'excel.import.maxRows', '50000', 'Y', 'admin', sysdate(), '', null, '多维表格 Excel 导入单工作表行数上限（含表头行）'
where not exists (select 1 from sys_config where config_key = 'excel.import.maxRows');
