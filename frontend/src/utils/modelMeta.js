/**
 * 模型元信息纯函数（模型下拉的行内徽标 + 悬浮详情卡片共用）。
 *
 * <p>为什么单独抽文件：窗口的 K/M 写法、上下文档位梯子、简介拼装要同时被
 * ModelPicker 与 ModelDetailPopover 使用，写在组件里会各写一份，两处数字对不上。
 * 这里不碰 Vue / DOM，可以直接单测。
 */

/**
 * 上下文档位（token）。与思考强度一样做成"离散档位"而不是连续拖动：
 * 300K / 600K 两档，外加模型自己声明的窗口作为最后一档。
 * <p>按 1024 进制取值（300K = 307200、600K = 614400），刻度才会显示成 300K / 600K
 * 而不是 293K / 585K。窗口小于某档时该档不出现，只保留模型窗口本身。
 */
const CTX_STOPS = [307200, 614400]

/**
 * 某模型的上下文档位：不超过模型窗口，最后一档固定是模型窗口本身。
 *
 * @param {number} maxWindow 模型声明的窗口（/api/models 的 maxInputTokens）
 * @returns {number[]} 不足两档时返回单元素数组（调用方据此禁用滑块）
 */
export function contextLadder(maxWindow) {
  const max = Number(maxWindow)
  if (!Number.isFinite(max) || max <= 0) return []
  return [...CTX_STOPS.filter((v) => v < max), max]
}

/**
 * token 缩写：1048576 → 1M，131072 → 128K。
 * <p>与模型下拉里的徽标同口径（1024 进制），不沿用 fmtCompact 的 1.2k ——
 * 厂商宣传的窗口就是 128K/200K，换成 131.1K 反而要用户换算。
 */
export function formatWindow(n) {
  const v = Number(n)
  if (!Number.isFinite(v) || v <= 0) return ''
  if (v >= 1048576) return `${+(v / 1048576).toFixed(1)}M`
  if (v >= 1024) return `${Math.round(v / 1024)}K`
  return String(v)
}

const PROVIDER_LABEL = {
  zhipu: '智谱 GLM',
  qwen: '通义千问',
  deepseek: 'DeepSeek',
  moonshot: 'Kimi',
  bytedance: '豆包',
  qianfan: '文心一言',
  hunyuan: '腾讯混元',
  minimax: 'MiniMax',
  ollama: 'Ollama 本地',
  openai: 'OpenAI',
  anthropic: 'Anthropic',
  gemini: 'Gemini',
  custom: '自定义模型',
  'openai-compatible': '自定义模型'
}

const CAP_LABEL = {
  vision: '视觉理解',
  function_calling: '工具调用',
  json_mode: 'JSON 输出',
  audio: '语音输入'
}

/**
 * 创作模式（图片/视频）模型下拉的说明行。
 *
 * <p>对话模型的说明走 {@link modelIntro}（厂商 + 能力 + 上下文窗口）；图片/视频没有上下文窗口，
 * 硬套会得到"未声明上下文窗口"这种噪音。这里只保留两件对选择有用的事：厂商/协议 + 生成能力。
 *
 * @param {object} m /api/models 返回的单个模型项
 * @returns {string} 认不出任何信息时返回空串（模板据此不渲染第二行）
 */
export function creativeModelDesc(m) {
  if (!m) return ''
  const provider = String(m.provider || '').toLowerCase()
  // 自定义模型的 provider 恒为 custom，真正有辨识度的是它配置的模型名
  if (provider === 'custom' || provider === 'openai-compatible') {
    return ['自定义', m.model].filter(Boolean).join(' · ')
  }
  const brand = CREATIVE_PROVIDER_LABEL[provider] || provider
  const caps = (Array.isArray(m.capabilities) ? m.capabilities : [])
    .map((c) => CREATIVE_CAP_LABEL[c])
    .filter(Boolean)
  return [brand, caps.join('、')].filter(Boolean).join(' · ')
}

const CREATIVE_PROVIDER_LABEL = {
  qwen: '通义千问',
  wan: '通义万相',
  kuaishou: '可灵',
  zhipu: '智谱',
  openai: 'OpenAI'
}

/** 只翻译创作侧会下发的能力；对话能力（vision / function_calling）不进这个列表 */
const CREATIVE_CAP_LABEL = {
  'end-image': '首尾帧',
  'negative-prompt': '反向提示词',
  seed: '种子'
}

/**
 * 模型简介：由厂商 / 能力 / 窗口拼一句。
 *
 * <p>后端 {@code ModelInfo.desc} 字段存在但从未赋值，这里不新增配置项 ——
 * 这些信息（provider / capabilities / maxInputTokens）本来就在 /api/models 里，
 * 拼出来的文案至少每项都能在列表里对上，不是凭空写的卖点。
 *
 * @param {object} m /api/models 返回的单个模型项
 * @returns {string} 空模型返回空串
 */
export function modelIntro(m) {
  if (!m) return ''
  const provider = String(m.provider || '').toLowerCase()
  const brand = PROVIDER_LABEL[provider] || (provider || '模型')
  const name = m.label || m.model || m.name || ''
  const custom = provider === 'custom' || provider === 'openai-compatible'
  const caps = (Array.isArray(m.capabilities) ? m.capabilities : [])
    .map((c) => CAP_LABEL[c])
    .filter(Boolean)
  const window = Number(m.maxInputTokens)

  const parts = [custom ? `${brand}「${name}」` : `${brand} · ${name}`]
  if (caps.length) parts.push(`支持${caps.join('、')}`)
  parts.push(Number.isFinite(window) && window > 0 ? `上下文窗口 ${formatWindow(window)}` : '未声明上下文窗口')
  return `${parts.join('；')}。`
}
