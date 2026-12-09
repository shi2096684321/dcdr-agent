/**
 * 「消息里记录的模型」→ 厂商品牌 key（决定用哪个图标）。
 *
 * <p>消息落库的 {@code model} 是模型配置的 name（如 {@code deepseek-chat}、{@code custom:<uuid>}），
 * 配置本身带 {@code provider} 与真实模型名（如 {@code deepseek-v4-flash}、
 * {@code deepseek-ai/DeepSeek-V3}）。所以先按 name 找到配置，再看 provider / model / label；
 * 配置查不到（模型已删、自定义模型、或模型清单还没加载完）时退化成直接扫标识本身 ——
 * {@code deepseek-chat} 这类名字仍能命中。
 *
 * <p>纯函数，图标资源在 {@code assets/models}，这里只负责判断"是谁"。
 */

/** provider 精确映射：命中就不再看模型名 */
const BY_PROVIDER = {
  deepseek: 'deepseek',
  qwen: 'qwen',
  // 智谱的模型对外用 Z.ai 标（智谱的点阵是公司标，GLM 系列以 Z.ai 品牌露出）
  zhipu: 'zai',
  openai: 'openai',
  anthropic: 'anthropic',
  claude: 'anthropic',
  gemini: 'gemini',
  google: 'gemini',
  moonshot: 'moonshot',
  kimi: 'moonshot',
  ollama: 'ollama',
  // 下面几家原先没有图标, 会落到平台 logo(下拉里看着像"没配好"), 2026-11 补齐:
  // 字节的 provider 是 bytedance(火山方舟), 但内置清单里跑的是豆包 → 用子品牌标更好认
  bytedance: 'doubao',
  // 百度千帆 → 文心(ERNIE); baidu 公司标与其模型不是一回事, 统一用文心
  qianfan: 'wenxin',
  hunyuan: 'hunyuan',
  minimax: 'minimax',
  // 小米 → MiMo(小米大模型子品牌; 官方图标是 Xiaomi/MiMo 两行合排, 统一用 mimo 这一个 key)
  xiaomi: 'mimo',
  mimo: 'mimo',
  // 快手 → 可灵(视频模型)
  kuaishou: 'kling',
  // 通义万相属阿里通义系, 没有独立图标, 复用 qwen
  wan: 'qwen'
}

/**
 * 关键词兜底：自定义模型一律是 openai-compatible，只能靠模型名认厂商。
 * 顺序有意义 —— 先匹配到的先用（如 {@code qwen3.8-flash} 含 qwen，不会走到别家）。
 */
const BY_KEYWORD = [
  ['deepseek', 'deepseek'],
  ['qwen', 'qwen'],
  ['tongyi', 'qwen'],
  ['dashscope', 'qwen'],
  // 通义万相没有独立图标，按厂商口径复用通义（与 BY_PROVIDER.wan 一致）
  ['wan', 'qwen'],
  ['chatglm', 'zai'],
  ['glm', 'zai'],
  ['zhipu', 'zai'],
  ['z.ai', 'zai'],
  ['claude', 'anthropic'],
  ['anthropic', 'anthropic'],
  ['gemini', 'gemini'],
  ['moonshot', 'moonshot'],
  ['kimi', 'moonshot'],
  ['gpt', 'openai'],
  ['openai', 'openai'],
  // 中文名也进兜底表: 自定义模型常直接拿"文心一言/混元/豆包"当名称
  ['hunyuan', 'hunyuan'],
  ['hy4', 'hunyuan'],
  ['hy3', 'hunyuan'],
  ['混元', 'hunyuan'],
  ['minimax', 'minimax'],
  // 小米 MiMo: 自定义模型里常直接写型号 MiMo-V2-Flash / 厂商名 xiaomi / 中文名
  ['mimo', 'mimo'],
  ['xiaomi', 'mimo'],
  ['小米', 'mimo'],
  ['doubao', 'doubao'],
  ['豆包', 'doubao'],
  ['bytedance', 'doubao'],
  ['ernie', 'wenxin'],
  ['wenxin', 'wenxin'],
  ['文心', 'wenxin'],
  ['qianfan', 'wenxin'],
  ['baidu', 'wenxin'],
  ['kling', 'kling'],
  ['可灵', 'kling'],
  ['ollama', 'ollama']
]

/**
 * @param {string} name  消息里的模型标识（模型配置 name）
 * @param {Array}  models 全局模型列表（/api/models 返回，可为空/未加载）
 * @returns {string} 品牌 key；认不出时返回 ''（调用方回退到平台 logo）
 */
export function resolveModelBrand(name, models) {
  if (!name) return ''
  const list = Array.isArray(models) ? models : []
  const cfg = list.find((m) => m && m.name === name)

  const provider = cfg ? String(cfg.provider || '').toLowerCase() : ''
  if (BY_PROVIDER[provider]) return BY_PROVIDER[provider]

  // provider 只是兜底线索：openai-compatible 是协议标识，不指向任何厂商，
  // 把它拼进 hay 会让每个自定义模型都命中 'openai'
  const parts = cfg ? [cfg.model, cfg.label] : [String(name)]
  if (cfg && provider && provider !== 'openai-compatible') parts.push(cfg.provider)
  const hay = parts.filter(Boolean).join(' ').toLowerCase()

  const hit = BY_KEYWORD.find(([kw]) => hay.includes(kw))
  return hit ? hit[1] : ''
}
