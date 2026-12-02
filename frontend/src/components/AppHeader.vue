<template>
  <header class="app-header">
    <div class="brand">
      <img class="brand-mark" :src="logoUrl" alt="DCDR" />
      <span class="brand-name">DCDR</span>
      <span class="brand-ver">v{{ appVersion }}</span>
    </div>

    <!-- 全局命令入口(搜索框形态)已收起: 它与侧栏「搜索会话」入口重叠, 顶栏只留全局动作。
         命令面板本身还在, 仍可用 Ctrl/⌘ + K 唤起(见 App.vue 的快捷键监听)。 -->

    <div class="header-right">
      <!-- 联网搜索开关原先在这里, 现已收敛到对话输入区(与文生图 / 深度思考同一组) ——
           它是"这一轮带不带联网", 属于发送前的上下文选择, 不该占顶栏 -->
      <ThemeToggle />

      <!-- V2.2 用户菜单 -->
      <el-dropdown v-if="authStore.isLoggedIn" trigger="click" @command="onUserCommand">
        <div class="user-trigger">
          <el-avatar :size="30" class="user-avatar">{{ avatarLetter }}</el-avatar>
          <span class="user-name">{{ authStore.username }}</span>
          <span v-if="authStore.isAdmin" class="user-role">admin</span>
        </div>
        <template #dropdown>
          <el-dropdown-menu>
            <el-dropdown-item command="profile" :icon="UserIcon">个人信息</el-dropdown-item>
            <el-dropdown-item command="notify" :icon="Bell">推送配置</el-dropdown-item>
            <el-dropdown-item command="password" :icon="Lock">修改密码</el-dropdown-item>
            <el-dropdown-item v-if="authStore.isAdmin" command="admin" :icon="Setting">管理后台</el-dropdown-item>
            <el-dropdown-item command="logout" :icon="SwitchButton" divided>退出登录</el-dropdown-item>
          </el-dropdown-menu>
        </template>
      </el-dropdown>
      <el-button v-else type="primary" size="default" @click="emit('show-auth')">登录 / 注册</el-button>
    </div>
  </header>

  <!-- 修改密码对话框 -->
  <el-dialog v-model="pwdDialogVisible" title="修改密码" width="420px">
    <el-form label-width="80px">
      <el-form-item label="原密码">
        <el-input v-model="pwdForm.oldPassword" type="password" show-password />
      </el-form-item>
      <el-form-item label="新密码">
        <el-input v-model="pwdForm.newPassword" type="password" placeholder="8 位以上" show-password />
      </el-form-item>
    </el-form>
    <template #footer>
      <el-button @click="pwdDialogVisible = false">取消</el-button>
      <el-button type="primary" :loading="pwdLoading" @click="submitChangePassword">确认</el-button>
    </template>
  </el-dialog>

  <!-- V3.3 推送配置 -->
  <NotifyConfigDialog v-model="notifyConfigVisible" />
</template>

<script setup>
import { reactive, ref, computed } from 'vue'
import { User as UserIcon, Lock, Setting, SwitchButton, Bell } from '@element-plus/icons-vue'
import { ElMessage, ElMessageBox } from 'element-plus'
import { useAuthStore } from '@/stores/auth'
import { changePassword } from '@/api/auth'
import { extractMessage } from '@/api'
import ThemeToggle from '@/components/ThemeToggle.vue'
import NotifyConfigDialog from '@/components/NotifyConfigDialog.vue'
import logoUrl from '@/assets/dcdr-logo.png'
// 版本号来自虚拟模块(见 vite.config.js): 唯一真值源是 package.json。
// 此前这里是硬编码的 "v3.1", package.json 升到 3.2.0-ui 后它一直没跟着改。
import appVersion from 'virtual:app-version'

// 顶栏不再有任何 prop: 模型选择器 / 联网搜索都在对话输入区, 全局搜索框已收起
const emit = defineEmits(['update:mode', 'show-auth'])

const authStore = useAuthStore()

const avatarLetter = computed(() => (authStore.username || '?').charAt(0).toUpperCase())

function onUserCommand(cmd) {
  if (cmd === 'logout') {
    ElMessageBox.confirm('确定要退出登录吗?', '提示', { type: 'warning' })
      .then(async () => {
        await authStore.logout()
        ElMessage.success('已退出登录')
        emit('update:mode', 'chat')
      })
      .catch(() => {})
  } else if (cmd === 'admin') {
    emit('update:mode', 'admin')
  } else if (cmd === 'password') {
    pwdDialogVisible.value = true
  } else if (cmd === 'notify') {
    // V3.3: 推送配置与任务解耦, 从用户菜单随时可改
    notifyConfigVisible.value = true
  } else if (cmd === 'profile') {
    ElMessage.info(`当前账号: ${authStore.username} (${authStore.user?.role || '-'})`)
  }
}

// V3.3 推送配置
const notifyConfigVisible = ref(false)

// 修改密码
const pwdDialogVisible = ref(false)
const pwdLoading = ref(false)
const pwdForm = reactive({ oldPassword: '', newPassword: '' })

async function submitChangePassword() {
  if (!pwdForm.oldPassword || !pwdForm.newPassword) {
    ElMessage.warning('请填写完整')
    return
  }
  if (pwdForm.newPassword.length < 8) {
    ElMessage.warning('新密码至少 8 位')
    return
  }
  pwdLoading.value = true
  try {
    await changePassword(pwdForm.oldPassword, pwdForm.newPassword)
    ElMessage.success('密码修改成功')
    pwdDialogVisible.value = false
    pwdForm.oldPassword = ''
    pwdForm.newPassword = ''
  } catch (e) {
    ElMessage.error(extractMessage(e) || '修改失败')
  } finally {
    pwdLoading.value = false
  }
}
</script>

<style scoped>
.app-header {
  position: relative;
  z-index: 2;
  flex: none;
  height: var(--dcdr-header-h);
  display: flex;
  align-items: center;
  gap: 16px;
  padding: 0 20px;
  background: var(--dcdr-header-bg);
  border-bottom: 1px solid var(--dcdr-border);
  -webkit-backdrop-filter: blur(14px); backdrop-filter: blur(14px);
}

/* ---------- 品牌 ---------- */
.brand {
  display: flex;
  align-items: center;
  gap: 10px;
  flex: none;
}

.brand-mark {
  width: 32px;
  height: 32px;
  border-radius: 10px;
  object-fit: cover;
  box-shadow: var(--dcdr-glow-accent);
}

.brand-name {
  font-family: var(--dcdr-font-mono);
  font-size: var(--dcdr-fs-lg);
  font-weight: 700;
  letter-spacing: 0.5px;
  color: var(--dcdr-text-1);
}

.brand-ver {
  font-family: var(--dcdr-font-mono);
  font-size: var(--dcdr-fs-2xs);
  padding: 2px 6px;
  border-radius: var(--dcdr-radius-pill);
  background: var(--dcdr-hover);
  color: var(--dcdr-text-2);
}

/* ---------- 右侧 ---------- */
.header-right {
  margin-left: auto;
  display: flex;
  align-items: center;
  gap: 10px;
  flex: none;
}

/* ---------- 用户 ---------- */
.user-trigger {
  display: flex;
  align-items: center;
  gap: 8px;
  padding: 4px 8px;
  border-radius: var(--dcdr-radius-pill);
  cursor: pointer;
  transition: background var(--dcdr-dur) var(--dcdr-ease);
}

.user-trigger:hover {
  background: var(--dcdr-hover);
}

.user-avatar {
  background: linear-gradient(135deg, var(--dcdr-accent-2) 0%, var(--dcdr-accent) 100%);
  color: #fff;
  font-weight: 600;
  font-size: var(--dcdr-fs-sm);
}

.user-name {
  font-size: var(--dcdr-fs-sm);
  color: var(--dcdr-text-1);
  max-width: 100px;
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}

.user-role {
  font-family: var(--dcdr-font-mono);
  font-size: var(--dcdr-fs-2xs);
  padding: 2px 6px;
  border-radius: var(--dcdr-radius-pill);
  background: rgba(255, 143, 163, 0.16);
  color: var(--dcdr-danger);
}

/* 窄屏 / 减少透明度时 base.css 会全局关掉 backdrop-filter(见第 2 项), 而 --dcdr-header-bg
   在深色下只有 3% 白 —— 没了模糊就几乎全透明, 消息会贴着顶栏文字后面滚过去。
   这里补回实色底。 */
@media (max-width: 768px) {
  .app-header { background: var(--dcdr-surface); }
}
</style>
