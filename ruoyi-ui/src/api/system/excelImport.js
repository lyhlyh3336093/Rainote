import request from '@/utils/request'

// 获取 Excel 导入限制配置（页面回显）
export function getExcelImportConfig() {
  return request({
    url: '/system/excelImportConfig',
    method: 'get'
  })
}

// 修改 Excel 导入限制配置 { maxFileSize: "10MB", maxRows: 50000 }
// sys_config 落库 + 运行时生效，无需重启
export function updateExcelImportConfig(data) {
  return request({
    url: '/system/excelImportConfig',
    method: 'put',
    data: data
  })
}
