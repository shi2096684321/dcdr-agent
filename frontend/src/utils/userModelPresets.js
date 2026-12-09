/**
 * 自定义模型表单的内置选项。
 *
 * <p>纯前端预填值，不参与校验：真正的协议/档位校验在后端（UserModelService）。
 * 单独放 utils 是为了让 UserModelDialog 保持在 400 行以内。
 */

/** 模型类型：与后端 ModelType 的取值一致 */
export const MODEL_TYPES = [
  { value: 'CHAT', label: '对话' },
  { value: 'IMAGE', label: '图片' },
  { value: 'VIDEO', label: '视频' }
]

/** 视频只有这两套已实现的协议；baseUrl/model 用于新增时预填 */
export const VIDEO_PROTOCOLS = [
  { value: 'kling', label: '可灵 (Kling)', baseUrl: 'https://api.klingai.com', model: 'kling-v1' },
  { value: 'wan', label: '通义万相 (DashScope)', baseUrl: 'https://dashscope.aliyuncs.com', model: 'wan2.7-t2v-2026-06-12', i2v: 'happyhorse-1.1-i2v' }
]

/** 对话模型常见 OpenAI 兼容厂商（只用于自动填 endpoint/模型名） */
export const CHAT_PRESETS = [
  { label: 'DeepSeek', baseUrl: 'https://api.deepseek.com', model: 'deepseek-chat' },
  { label: '通义千问 (DashScope)', baseUrl: 'https://dashscope.aliyuncs.com/compatible-mode/v1', model: 'qwen-plus' },
  { label: '智谱 GLM', baseUrl: 'https://open.bigmodel.cn/api/paas/v4', model: 'glm-4-plus' },
  { label: 'Kimi (Moonshot)', baseUrl: 'https://api.moonshot.cn/v1', model: 'moonshot-v1-8k' },
  { label: '百度文心 (千帆)', baseUrl: 'https://qianfan.baidubce.com/v2', model: 'ernie-5.1' },
  { label: '腾讯混元 (TokenHub)', baseUrl: 'https://tokenhub.tencentmaas.com/v1', model: 'hy4' },
  { label: 'MiniMax', baseUrl: 'https://api.minimax.cn/v1', model: 'MiniMax-M3.1-Flash' },
  { label: 'Ollama (本地)', baseUrl: 'http://localhost:11434/v1', model: 'llama3' },
  { label: 'SiliconFlow', baseUrl: 'https://api.siliconflow.cn/v1', model: 'deepseek-ai/DeepSeek-V3' }
]

/** 思考档位声明：与后端 thinkingEfforts 同口径（auto / none / 逗号分隔档位名） */
export const THINKING_EFFORT_OPTIONS = [
  { value: 'auto', label: '自动（按 Base URL 识别厂商）' },
  { value: 'none', label: '不支持（该模型没有思考档位）' },
  { value: 'low,medium,high', label: '低 / 中 / 高' },
  { value: 'low,medium,xhigh', label: '低 / 中 / 极高（Qwen3.8）' },
  { value: 'low,high,max', label: '低 / 高 / 最大（DeepSeek）' }
]

/** 输出上限做成档位而不是自由填数字：填错的后果(正文空白)与那个数字之间没有直观联系 */
export const OUTPUT_LIMITS = [
  { value: 8192, label: '8K · 日常对话' },
  { value: 16384, label: '16K · 长回答 / 代码' },
  { value: 32768, label: '32K · 长文分析' },
  { value: 65536, label: '64K · 超长输出（部分模型不支持）' }
]
