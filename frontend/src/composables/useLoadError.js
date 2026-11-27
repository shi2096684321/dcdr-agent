import { ref } from 'vue'
import { ElMessage } from 'element-plus'
import { extractMessage } from '@/api/http'

/**
 * 列表 / 主数据加载的失败态。
 * <p>
 * 接口失败时分两种情况, 处理不同:
 * <ul>
 *   <li>列表是空的 → 置 loadError, 模板用 ErrorState 顶替「暂无 XX」。
 *       否则加载失败和库是空的长得一模一样, 用户会以为数据没了。</li>
 *   <li>列表里还有旧数据 → 数据照常显示, 只弹一次提示(不把能看的数据换成报错)。</li>
 * </ul>
 * 用法:
 * <pre>
 *   const { loadError, loadOk, loadFail } = useLoadError()
 *   async function load() {
 *     try { items.value = await api(); loadOk() }
 *     catch (e) { loadFail(e, '加载 XX 失败', items.value.length > 0) }
 *   }
 * </pre>
 * 模板里把原来判断「非 loading 且为空」的分支前面加一条:
 * <pre>&lt;ErrorState v-if="loadError" :message="loadError" @retry="load" /&gt;</pre>
 * 放在 v-loading 容器内部, 加载中时遮罩盖住它, 不用再额外判 loading。
 */
export function useLoadError() {
  const loadError = ref('')

  /** 加载成功: 清掉上一次的失败态 */
  const loadOk = () => { loadError.value = '' }

  /**
   * 加载失败。
   * @param e 接口抛出的错误
   * @param {string} fallback 取不到可展示信息时的兜底文案
   * @param {boolean} [hasData] 列表里是否已有旧数据(有则只提示, 不置失败态)
   */
  const loadFail = (e, fallback, hasData = false) => {
    const msg = extractMessage(e) || fallback
    if (hasData) ElMessage.error(msg)
    else loadError.value = msg
  }

  return { loadError, loadOk, loadFail }
}
