<template>
  <!--
    新建空间（V4.0 交互重构）。
    <p>从旧 WorkspaceSelector 的新建表单拆出来：旧弹窗把"选空间 / 改设置 / 建空间"塞在一处，
    用户已绑定时再看到它就像页面级设置；这里只负责"建一个目录级容器"。
  -->
  <div v-if="visible" class="ws-mask" @click.self="close">
    <div class="ws-dialog" role="dialog" aria-label="新建空间">
      <div class="ws-dialog-head">
        <h3>新建空间</h3>
        <button class="ws-close" type="button" @click="close" aria-label="关闭">×</button>
      </div>

      <p class="ws-tip">
        一个空间 = 一个被授权的目录。文件权限：<b>只读</b>仅能查看；<b>可写</b>能改文件；
        <b>可写可删</b>还能删除（删除会先进回收区，<b>可撤销</b>）。
      </p>

      <div class="ws-form">
        <input v-model="form.rootPath" class="ws-input mono" placeholder="D:\\Projects\\my-project 或 /Users/me/work/my-project" />
        <!-- 打开磁盘逐级选择：手打绝对路径是最容易出错的一步，一个字符错了就白填 -->
        <button class="ws-browse" type="button" @click="openPicker" title="打开磁盘目录选择">浏览…</button>
      </div>
      <div class="ws-form ws-form-second">
        <input v-model="form.name" class="ws-input" placeholder="名称（留空则用目录名）" />
        <select v-model="form.accessLevel" class="ws-select">
          <option value="READ">只读</option>
          <option value="WRITE">可写</option>
          <option value="FULL">可写可删</option>
        </select>
      </div>

      <div class="ws-actions">
        <button class="ws-primary" type="button" :disabled="saving" @click="create">
          {{ saving ? '添加中…' : '添加空间' }}
        </button>
      </div>

      <p class="ws-hint">
        路径是运行本服务的这台机器上的真实目录。添加后可随时在组头「⋯」里改档位或移除；
        移除不会删除磁盘上的任何文件。
      </p>
    </div>

    <!-- 目录浏览面板：盘符 → 逐级下钻 → 选中回填 -->
    <div v-if="picker.open" class="ws-mask ws-mask-top" @click.self="picker.open = false">
      <div class="ws-dialog ws-picker">
        <div class="ws-dialog-head">
          <h3>选择目录</h3>
          <button class="ws-close" type="button" @click="picker.open = false" aria-label="关闭">×</button>
        </div>

        <div class="ws-roots">
          <button
            v-for="r in picker.roots"
            :key="r.path"
            class="ws-root"
            :class="{ active: picker.path === r.path }"
            type="button"
            @click="go(r.path)"
          >{{ r.name }}</button>
        </div>

        <div class="ws-crumbs">
          <button class="ws-crumb-up" type="button" :disabled="!picker.parent" @click="go(picker.parent)" title="上一级">↑</button>
          <template v-for="(c, i) in crumbs" :key="i">
            <span v-if="i" class="ws-crumb-sep">›</span>
            <button class="ws-crumb" type="button" @click="go(c.path)">{{ c.label }}</button>
          </template>
        </div>

        <div class="ws-picker-list">
          <button v-for="d in picker.children" :key="d.path" class="ws-dir" type="button" @click="go(d.path)">
            <svg viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.7" stroke-linecap="round" stroke-linejoin="round">
              <path d="M3.5 7.2c0-.9.7-1.6 1.6-1.6h4l2 2.2h7.8c.9 0 1.6.7 1.6 1.6v9c0 .9-.7 1.6-1.6 1.6H5.1c-.9 0-1.6-.7-1.6-1.6V7.2z"/>
            </svg>
            <span class="ws-dir-name">{{ d.name }}</span>
          </button>
          <div v-if="!picker.children.length" class="ws-empty">该目录下没有子目录</div>
        </div>

        <div class="ws-picker-foot">
          <span class="ws-picker-path mono" :title="picker.path">{{ picker.path }}</span>
          <button class="ws-ghost" type="button" @click="picker.open = false">取消</button>
          <button class="ws-primary" type="button" @click="choosePath">选择此目录</button>
        </div>
      </div>
    </div>
  </div>
</template>

<script setup>
/**
 * 新建空间：路径 + 名称 + 档位，附带系统目录下钻。
 *
 * <p>为什么保留"打开磁盘"：浏览器出于安全限制拿不到本机绝对路径
 * （`webkitdirectory` 只给相对路径、`showDirectoryPicker()` 只给 handle），
 * 只能由运行在本机的后端枚举目录（`/api/workspaces/browse`），前端负责逐级下钻。
 *
 * <p>创建成功后只 emit `created`，绑定与否由调用方决定 —— 组头新建的场景不需要绑定会话，
 * 未绑定会话选空间的场景才需要。
 */
import { computed, ref, watch } from 'vue'
import { ElMessage } from 'element-plus'
import { createWorkspace, browseDirs } from '@/api'

const props = defineProps({
  visible: { type: Boolean, default: false }
})

const emit = defineEmits(['update:visible', 'created'])

const saving = ref(false)
const form = ref({ rootPath: '', name: '', accessLevel: 'READ' })

/** 目录浏览面板状态 */
const picker = ref({ open: false, path: '', parent: null, roots: [], children: [] })

/** 把绝对路径切成可点击的面包屑；Windows 盘符(D:\)单独处理，其余按分隔符推 */
const crumbs = computed(() => {
  const p = picker.value.path
  if (!p) return []
  const win = p.includes('\\')
  const sep = win ? '\\' : '/'
  const segs = p.split(sep).filter(Boolean)
  const out = []
  // POSIX 以 / 开头时，首个片段要拼在根后而不是当成相对名的开头
  let acc = win ? '' : (p.startsWith('/') ? '/' : '')
  segs.forEach((seg) => {
    if (win && seg.endsWith(':')) {
      acc = seg + sep
    } else if (!acc || acc.endsWith(sep)) {
      acc = acc + seg
    } else {
      acc = acc + sep + seg
    }
    out.push({ label: seg, path: acc })
  })
  return out
})

function close() {
  emit('update:visible', false)
}

function applyDir(r) {
  picker.value = {
    open: true,
    path: r?.path || '',
    parent: r?.parent || null,
    roots: r?.roots || [],
    children: r?.children || []
  }
}

/** 打开面板：优先从已填的路径开始，让用户接着上次的位置往下走 */
async function openPicker() {
  try {
    applyDir(await browseDirs(form.value.rootPath.trim() || ''))
  } catch (e) {
    // 首次打不开就直接说原因（非管理员 / 开关关闭），不要留一个空面板让用户猜
    ElMessage.error(e?.message || '无法打开目录选择')
  }
}

async function go(path) {
  if (!path) return
  try {
    applyDir(await browseDirs(path))
  } catch (e) {
    // 进某个子目录失败（无权限）不该把整个面板关掉，保留当前位置让用户换一条路
    ElMessage.error(e?.message || '无法读取该目录')
  }
}

function choosePath() {
  const p = picker.value.path
  if (!p) return
  form.value.rootPath = p
  if (!form.value.name.trim()) {
    // 名称留空时用末级目录名，否则列表里全是"未命名"没法区分
    form.value.name = p.split(/[\\/]/).filter(Boolean).pop() || ''
  }
  picker.value.open = false
}

async function create() {
  if (!form.value.rootPath.trim()) {
    ElMessage.warning('请填写目录路径')
    return
  }
  saving.value = true
  try {
    const w = await createWorkspace({
      name: form.value.name || undefined,
      rootPath: form.value.rootPath.trim(),
      accessLevel: form.value.accessLevel
    })
    form.value = { rootPath: '', name: '', accessLevel: 'READ' }
    emit('created', w)
    close()
    ElMessage.success('空间已添加')
  } catch (e) {
    ElMessage.error(e?.message || '添加失败')
  } finally {
    saving.value = false
  }
}

// 每次打开都从干净表单开始：上次填了一半的路径留着，用户会以为被"记住"了
watch(() => props.visible, (v) => {
  if (v) {
    form.value = { rootPath: '', name: '', accessLevel: 'READ' }
    picker.value.open = false
  }
})
</script>

<style scoped>
.ws-mask {
  position: fixed; inset: 0; background: rgba(3, 5, 12, .6);
  display: flex; align-items: center; justify-content: center; z-index: var(--dcdr-z-modal);
}
.ws-mask-top { z-index: calc(var(--dcdr-z-modal) + 100); }
.ws-dialog {
  width: 560px; max-height: 80vh; overflow: auto;
  background: var(--dcdr-surface);
  border: 1px solid var(--dcdr-border);
  border-radius: var(--dcdr-radius-card);
  box-shadow: var(--dcdr-shadow-pop);
  padding: 20px;
}
.ws-dialog-head { display: flex; align-items: center; justify-content: space-between; }
.ws-dialog-head h3 { margin: 0; font-size: var(--dcdr-fs-md); color: var(--dcdr-text-1); }
.ws-close {
  border: none; background: transparent; font-size: var(--dcdr-fs-xl); cursor: pointer;
  color: var(--dcdr-text-3); line-height: 1;
}
.ws-close:hover { color: var(--dcdr-text-1); }

.ws-tip { margin: 8px 0 14px; font-size: var(--dcdr-fs-xs); color: var(--dcdr-text-2); line-height: 1.6; }
.ws-tip b { color: var(--dcdr-text-1); }

.ws-form { display: flex; gap: 8px; }
.ws-form-second { margin-top: 8px; }
.ws-input {
  flex: 1; height: 30px; border: 1px solid var(--dcdr-border); border-radius: 6px; padding: 0 8px;
  font-size: var(--dcdr-fs-xs); background: var(--dcdr-surface-2); color: var(--dcdr-text-1);
}
.ws-input::placeholder { color: var(--dcdr-text-3); }
.ws-input:focus { border-color: var(--dcdr-accent-line); outline: none; }
.ws-select {
  height: 30px; border: 1px solid var(--dcdr-border); border-radius: 6px; padding: 0 6px;
  font-size: var(--dcdr-fs-xs); background: var(--dcdr-surface-2); color: var(--dcdr-text-1);
}
.ws-browse {
  height: 30px; padding: 0 10px; border-radius: 6px; font-size: var(--dcdr-fs-xs); cursor: pointer;
  border: 1px solid var(--dcdr-border); background: var(--dcdr-surface-2);
  color: var(--dcdr-text-2); white-space: nowrap;
}
.ws-browse:hover { color: var(--dcdr-text-1); border-color: var(--dcdr-border-strong); }

.ws-actions { display: flex; justify-content: flex-end; margin-top: 14px; }
.ws-primary {
  height: 30px; padding: 0 14px; border-radius: 6px; border: none;
  background-image: var(--dcdr-accent-grad); color: var(--dcdr-text-inverse);
  font-size: var(--dcdr-fs-xs); font-weight: 600; cursor: pointer;
}
.ws-primary:disabled { opacity: .6; cursor: default; }
.ws-ghost {
  height: 30px; padding: 0 12px; border-radius: 6px; font-size: var(--dcdr-fs-xs); cursor: pointer;
  border: 1px solid var(--dcdr-border); background: var(--dcdr-surface-2); color: var(--dcdr-text-2);
}
.ws-hint { margin: 10px 0 0; font-size: var(--dcdr-fs-xs); color: var(--dcdr-text-3); line-height: 1.6; }
.ws-hint b { color: var(--dcdr-text-2); }

/* ===== 目录浏览面板 ===== */
.ws-picker { width: 640px; display: flex; flex-direction: column; gap: 10px; }
.ws-roots { display: flex; flex-wrap: wrap; gap: 6px; }
.ws-root {
  padding: 3px 10px; border-radius: var(--dcdr-radius-pill); font-size: var(--dcdr-fs-xs); cursor: pointer;
  border: 1px solid var(--dcdr-border); background: var(--dcdr-surface-2); color: var(--dcdr-text-2);
}
.ws-root:hover { border-color: var(--dcdr-border-strong); color: var(--dcdr-text-1); }
.ws-root.active {
  border-color: var(--dcdr-accent-line); color: var(--dcdr-accent); background: var(--dcdr-accent-wash);
}
.ws-crumbs { display: flex; align-items: center; gap: 2px; flex-wrap: wrap; font-size: var(--dcdr-fs-xs); }
.ws-crumb, .ws-crumb-up {
  border: none; background: transparent; cursor: pointer; color: var(--dcdr-text-2);
  font-size: var(--dcdr-fs-xs); padding: 2px 4px; border-radius: 4px;
}
.ws-crumb:hover, .ws-crumb-up:hover:not(:disabled) { background: var(--dcdr-hover); color: var(--dcdr-text-1); }
.ws-crumb-up:disabled { opacity: .4; cursor: default; }
.ws-crumb-sep { color: var(--dcdr-text-3); }
.ws-picker-list { max-height: 280px; overflow: auto; display: flex; flex-direction: column; gap: 2px; }
.ws-dir {
  display: flex; align-items: center; gap: 6px; padding: 6px 8px; border-radius: 6px;
  border: none; background: transparent; cursor: pointer; color: var(--dcdr-text-2);
  font-size: var(--dcdr-fs-xs); text-align: left;
}
.ws-dir:hover { background: var(--dcdr-hover); color: var(--dcdr-text-1); }
.ws-dir svg { width: 14px; height: 14px; color: var(--dcdr-text-3); flex: none; }
.ws-dir-name { overflow: hidden; text-overflow: ellipsis; white-space: nowrap; }
.ws-picker-foot { display: flex; align-items: center; gap: 8px; }
.ws-picker-path {
  flex: 1; min-width: 0; font-size: var(--dcdr-fs-xs); color: var(--dcdr-text-3);
  overflow: hidden; text-overflow: ellipsis; white-space: nowrap;
}
.ws-empty { font-size: var(--dcdr-fs-xs); color: var(--dcdr-text-3); padding: 6px 2px; }
</style>
