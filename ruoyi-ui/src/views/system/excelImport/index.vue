<template>
  <div class="app-container">
    <el-card class="box-card">
      <div slot="header" class="clearfix">
        <span>Excel 导入限制配置</span>
        <span class="header-tip">多维表格 Excel（.xlsx）导入的文件大小与行数上限，保存后立即生效，无需重启</span>
      </div>

      <el-form ref="form" :model="form" :rules="rules" label-width="140px" v-loading="loading" style="max-width: 640px">
        <el-form-item label="文件大小上限" prop="maxFileSize">
          <el-input v-model="form.maxFileSize" placeholder="如 10MB / 512KB / 1GB" clearable style="width: 240px">
            <template slot="append">{{ current.maxFileSizeDisplay || '—' }}</template>
          </el-input>
          <div class="form-tip">
            支持单位写法（B / KB / MB / GB）；不得超过 Spring multipart 上传上限<template v-if="current.multipartMaxFileSizeDisplay">（当前 {{ current.multipartMaxFileSizeDisplay }}）</template>
          </div>
        </el-form-item>

        <el-form-item label="行数上限" prop="maxRows">
          <el-input-number v-model="form.maxRows" :min="1" :max="1000000" :step="1000" :controls="false" style="width: 240px" />
          <span class="form-tip inline">单工作表行数上限（含表头行），分片合并后的总行数同样受此约束</span>
        </el-form-item>

        <el-form-item>
          <el-button type="primary" size="mini" :loading="saving" @click="handleSave" v-hasPermi="['system:excelImport:edit']">保 存</el-button>
          <el-button size="mini" @click="getConfig">重 置</el-button>
        </el-form-item>
      </el-form>

      <el-alert
        title="配置说明"
        type="info"
        :closable="false"
        style="max-width: 640px"
        description="当前值持久化于 sys_config（键 excel.import.maxFileSize / excel.import.maxRows），应用启动时自动加载并覆盖 application.yml 的默认值；前端上传预检经 /system/dwtable/excelImportLimits 实时同步，调整后用户端无需刷新代码。"
      />
    </el-card>
  </div>
</template>

<script>
import { getExcelImportConfig, updateExcelImportConfig } from '@/api/system/excelImport'

export default {
  name: 'ExcelImportConfig',
  data() {
    return {
      loading: false,
      saving: false,
      // 服务端当前生效值快照（append 提示与文案展示用）
      current: {},
      form: {
        maxFileSize: undefined,
        maxRows: 50000
      },
      rules: {
        maxFileSize: [
          { required: true, message: '文件大小上限不能为空', trigger: 'blur' },
          { pattern: /^\d+(\.\d+)?\s*(b|kb|mb|gb)$/i, message: '格式示例：10MB / 512KB / 1GB', trigger: 'blur' }
        ],
        maxRows: [
          { required: true, message: '行数上限不能为空', trigger: 'blur' }
        ]
      }
    }
  },
  created() {
    this.getConfig()
  },
  methods: {
    // 服务端当前生效值回显（原串保持输入形态，如 "10MB"）
    getConfig() {
      this.loading = true
      getExcelImportConfig().then(res => {
        this.current = res.data || {}
        this.form.maxFileSize = this.current.maxFileSize
        this.form.maxRows = Number(this.current.maxRows)
      }).finally(() => {
        this.loading = false
      })
    },
    handleSave() {
      this.$refs.form.validate(valid => {
        if (!valid) return
        this.saving = true
        updateExcelImportConfig({
          maxFileSize: this.form.maxFileSize,
          maxRows: this.form.maxRows
        }).then(() => {
          this.$modal.msgSuccess('保存成功，已实时生效')
          this.getConfig()
        }).finally(() => {
          this.saving = false
        })
      })
    }
  }
}
</script>

<style scoped>
.header-tip {
  margin-left: 12px;
  font-size: 12px;
  color: #909399;
}
.form-tip {
  font-size: 12px;
  line-height: 20px;
  color: #909399;
}
.form-tip.inline {
  display: inline-block;
  margin-left: 10px;
}
</style>
