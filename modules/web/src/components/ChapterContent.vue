<template>
  <div class="title" data-chapterpos="0" ref="titleRef">{{ title }}</div>
  <div
    v-for="(block, index) in blocks"
    :key="index"
    ref="paragraphRef"
    :data-chapterpos="chapterPos[index]"
  >
    <img
      v-if="block.kind === 'img'"
      :class="block.cssClass"
      :style="block.styleCss"
      :src="block.url"
      :data-tap="block.tap"
      loading="lazy"
      @error.once="proxyImage"
      @click="onTapClick"
    />
    <p
      v-else
      :style="{ fontFamily, fontSize }"
      v-html="block.html"
      @error.capture="handleImgLoadError"
      @click="onTapClick"
    />
  </div>
  <Teleport to="body">
    <div v-if="tapVisible" class="tap-mask" @click.self="closeTap">
      <div class="tap-box">
        <div class="tap-hd">
          <span>{{ tapTitle }}</span>
          <span class="tap-close" @click="closeTap">✕</span>
        </div>
        <iframe class="tap-frame" :srcdoc="tapHtml" sandbox="allow-scripts" />
        <div class="tap-ft">
          展开/收起、图片放大可用；「加载更多」需要联网，请在 App 内操作
        </div>
      </div>
    </div>
  </Teleport>
</template>

<script setup lang="ts">
import { lazyRegex } from '@/utils/utils'
import API from '@api'
import jump from '@/plugins/jump'
import type { webReadConfig } from '@/web'

const store = useBookStore()
const readWidth = computed(() => store.config.readWidth)
const lineImgWidth = computed(() => store.config.fontSize * 2)
const bookUrl = computed(() => store.readingBook.bookUrl)

const props = defineProps<{
  chapterIndex: number
  contents: Array<string>
  title: string
  spacing: webReadConfig['spacing']
  fontFamily: string
  fontSize: string
}>()

/**
 * `src` 里可能带阅读自己的选项串（`url,{'click':'…','style':'text'}`），
 * 选项串里又有内嵌引号 —— 所以第二段用 `(?:['"][^>]+\})?` 一路吞到结尾的 `}`。
 * 与 App 侧 `AppPattern.imgPattern` 同构。
 */
const imgPatternStr =
  '<img[^>]*src=[\'"]([^\'"]*(?:[\'"][^>]+\\})?)[\'"][^>]*>'
const imgPattern = lazyRegex(imgPatternStr)
const imgPatternAll = lazyRegex(imgPatternStr, 'g')
const singleImgPattern = /^<img[^>]*src[^>]+>$/

const attrStyle = /data-img-style="([^"]*)"/
const attrClick = /data-img-click="([^"]*)"/
const attrWidth = /data-img-width="([^"]*)"/

interface ImgInfo {
  src: string
  style: string
  tap: string
  width: string
}

interface Block {
  kind: 'img' | 'text'
  url: string
  html: string
  cssClass: string
  styleCss: string
  tap: string
}

const decodeAttr = (value: string) =>
  value
    .replace(/&quot;/g, '"')
    .replace(/&#39;/g, "'")
    .replace(/&lt;/g, '<')
    .replace(/&gt;/g, '>')
    .replace(/&amp;/g, '&')

const escapeAttr = (value: string) =>
  value
    .replace(/&/g, '&amp;')
    .replace(/"/g, '&quot;')
    .replace(/'/g, '&#39;')
    .replace(/</g, '&lt;')
    .replace(/>/g, '&gt;')

/**
 * 服务端已把选项串搬进 `data-img-*`；这里再兜一层，
 * 防止直连旧版本后端 / 书源自带 `<usehtml>` 段落时 `,{…}` 残留在 `src` 里。
 */
const stripImgOptions = (src: string) => {
  const index = src.search(/,\s*\{/)
  return index >= 0 ? src.slice(0, index) : src
}

const parseTag = (tag: string): ImgInfo | null => {
  const match = tag.match(imgPattern())
  if (!match) return null
  const pick = (reg: RegExp) => decodeAttr(reg.exec(tag)?.[1] ?? '')
  return {
    src: stripImgOptions(match[1]),
    style: pick(attrStyle).toUpperCase(),
    tap: pick(attrClick),
    width: pick(attrWidth),
  }
}

/**
 * `data:` / `blob:` 直连；其余一律走 `/image`。
 * 行内图用 2 字宽（跟 App 的 `lineImgWidth` 对齐），整块图用正文宽。
 */
const imgUrl = (src: string, style: string) => {
  if (!src || /^(data|blob):/i.test(src)) return src
  return API.getProxyImageUrl(
    bookUrl.value,
    src,
    style === 'FULL' ? readWidth.value : lineImgWidth.value,
  )
}

const widthCss = (width: string) => {
  if (!width) return ''
  if (/^\d+$/.test(width)) return `width:${width}px`
  if (/^\d+(\.\d+)?%$/.test(width)) return `width:${width}`
  return ''
}

const cssClassOf = (info: ImgInfo) =>
  info.style === 'FULL' ? 'full' : info.tap ? 'chip' : 'inline'

const buildTag = (info: ImgInfo) => {
  const style = widthCss(info.width)
  const tap = info.tap ? ` data-tap="${escapeAttr(info.tap)}"` : ''
  return (
    `<img src="${escapeAttr(imgUrl(info.src, info.style))}"` +
    ` class="${cssClassOf(info)}"` +
    (style ? ` style="${style}"` : '') +
    tap +
    '>'
  )
}

const replaceImage = (content: string) =>
  content.replace(imgPatternAll(), match => {
    const info = parseTag(match)
    return info ? buildTag(info) : match
  })

/**
 * 一次遍历算好「整段就是一个图」还是「文本段」，
 * 避免模板里对同一段反复跑正则（原来 getImageSrc / replaceImage 各跑一遍）。
 */
const blocks = computed<Block[]>(() =>
  props.contents.map(content => {
    const text = String(content)
    // ContentProcessor 给每段都补了全角缩进（`　　`），单独成段的图要先 trim 掉
    // 才算得出「这一段只有一个图」；`String.trim` 认 U+3000，正则的 `\s` 不认。
    const standalone = text.trim()
    if (singleImgPattern.test(standalone)) {
      const info = parseTag(standalone)
      if (info) {
        return {
          kind: 'img',
          url: imgUrl(info.src, info.style),
          html: '',
          cssClass: cssClassOf(info),
          styleCss: widthCss(info.width),
          tap: info.tap,
        }
      }
    }
    return {
      kind: 'text',
      url: '',
      html: replaceImage(text),
      cssClass: '',
      styleCss: '',
      tap: '',
    }
  }),
)

const tapVisible = ref(false)
const tapTitle = ref('')
const tapHtml = ref('')
const tapLoading = ref(false)

const emptyDoc = (msg: string) =>
  '<!DOCTYPE html><html><head><meta charset="utf-8">' +
  '<style>body{font:14px/1.6 sans-serif;color:#8a919c;padding:32px 20px;text-align:center}</style>' +
  `</head><body>${msg}</body></html>`

const closeTap = () => {
  tapVisible.value = false
  tapHtml.value = ''
}

const openTap = async (tap: string) => {
  if (tapLoading.value) return
  tapLoading.value = true
  tapTitle.value = '加载中…'
  tapHtml.value = emptyDoc('正在获取…')
  tapVisible.value = true
  try {
    const { data } = await API.getTap(bookUrl.value, props.chapterIndex, tap)
    if (!data.isSuccess || !data.data) {
      tapTitle.value = '打不开'
      tapHtml.value = emptyDoc(data.errorMsg || '书源没有返回内容')
      return
    }
    const payload = JSON.parse(data.data) as {
      url?: string
      title?: string
      html?: string
      toast?: string
    }
    tapTitle.value = payload.title || '评论'
    tapHtml.value = payload.html || emptyDoc(payload.toast || '这本书源没有可展示的行内内容')
  } catch {
    tapTitle.value = '打不开'
    tapHtml.value = emptyDoc('请求失败，请检查 Web 服务连接')
  } finally {
    tapLoading.value = false
  }
}

/** 正文里的 img 用 data-tap 带着书源的 click 表达式，点它就回服务端算 */
const onTapClick = (event: MouseEvent) => {
  const el = (event.target as HTMLElement | null)?.closest?.(
    '[data-tap]',
  ) as HTMLElement | null
  const tap = el?.dataset?.tap
  if (!tap) return
  event.stopPropagation()
  event.preventDefault()
  openTap(tap)
}

const proxyImage = (event: Event) => {
  /* 获取IMG标签原始的src
    <img src="/test" />
    假设location.href = http://example.com
    event.target.src 返回 http://example.com/test
    (event.target as HTMLImageElement)?.getAttribute("src")  返回/test
  */
  const src = (event.target as HTMLImageElement)?.getAttribute('src')
  if (src == null || src.length === 0) return
  if (/^(data|blob):/i.test(src)) return
  ;(event.target as HTMLImageElement).src = API.getProxyImageUrl(
    bookUrl.value,
    src,
    readWidth.value,
  )
}

/**
 * 处理传入的IMG标签错误事件，自动替换图片的代理链接
 */
const handleImgLoadError = (event: Event) => {
  const target = event.target
  if (target instanceof HTMLImageElement) {
    proxyImage(event)
  }
}

const calculateWordCount = (paragraph: string) => {
  //内嵌图片文字为1
  const imagePlaceHolder = ' '
  return paragraph.replace(imgPatternAll(), imagePlaceHolder).length
}
const chapterPos = computed(() => {
  let pos = -1
  return Array.from(props.contents, content => {
    pos += calculateWordCount(content) + 1 //计算上一段的换行符
    return pos
  })
})

const titleRef = ref<HTMLElement>()
const paragraphRef = ref<HTMLParagraphElement[]>()
const scrollToReadedLength = (length: number) => {
  if (length === 0) return
  const paragraphIndex = chapterPos.value.findIndex(
    wordCount => wordCount >= length,
  )
  if (paragraphIndex === -1) return
  nextTick(() => {
    jump(paragraphRef.value![paragraphIndex], {
      duration: 0,
    })
  })
}
defineExpose({
  scrollToReadedLength,
})
let intersectionObserver: IntersectionObserver | null = null
const emit = defineEmits(['readedLengthChange'])
onMounted(() => {
  intersectionObserver = new IntersectionObserver(
    entries => {
      for (const { target, isIntersecting } of entries) {
        if (isIntersecting) {
          emit(
            'readedLengthChange',
            props.chapterIndex,
            parseInt((target as HTMLElement).dataset.chapterpos as string),
          )
        }
      }
    },
    {
      rootMargin: `0px 0px -${window.innerHeight - 24}px 0px`,
    },
  )
  intersectionObserver.observe(titleRef.value!)
  paragraphRef.value!.forEach(element => {
    intersectionObserver!.observe(element)
  })
})

onUnmounted(() => {
  intersectionObserver?.disconnect()
  intersectionObserver = null
})
</script>

<style lang="scss" scoped>
.title {
  margin-bottom: 57px;
  font:
    24px / 32px PingFangSC-Regular,
    HelveticaNeue-Light,
    'Helvetica Neue Light',
    'Microsoft YaHei',
    sans-serif;
}

p {
  display: block;
  word-wrap: break-word;
  /*   word-break: break-all; */
  letter-spacing: calc(v-bind('props.spacing.letter') * 1em);
  line-height: calc(1 + v-bind('props.spacing.line'));
  margin: calc(v-bind('props.spacing.paragraph') * 1em) 0;

  /* 老规则是 height:1em —— 行内插图和段评角标被压成 1 字高，正文里的图全废。
     现在只在「明确是行内小图」时收高，其余按原尺寸。 */
  :deep(img.inline) {
    max-width: 100%;
    height: auto;
    vertical-align: middle;
  }

  :deep(img.chip) {
    height: 1.05em;
    width: auto;
    vertical-align: -0.15em;
    cursor: pointer;
  }

  :deep(img.full) {
    display: block;
    width: 100%;
    margin: 0.4em 0;
  }
}

.full {
  display: block;
  width: 100%;
}

.inline {
  max-width: 100%;
  height: auto;
  vertical-align: middle;
}

.chip {
  height: 1.05em;
  width: auto;
  vertical-align: -0.15em;
  cursor: pointer;
}

.tap-mask {
  position: fixed;
  inset: 0;
  z-index: 3000;
  display: flex;
  align-items: center;
  justify-content: center;
  background: rgba(0, 0, 0, 0.55);
}

.tap-box {
  display: flex;
  flex-direction: column;
  width: min(92vw, 560px);
  height: min(86vh, 760px);
  overflow: hidden;
  background: #fff;
  border-radius: 14px;
  box-shadow: 0 12px 40px rgba(0, 0, 0, 0.28);
}

.tap-hd {
  display: flex;
  align-items: center;
  justify-content: space-between;
  padding: 10px 14px;
  font-size: 14px;
  color: #333;
  border-bottom: 1px solid #eee;
}

.tap-close {
  padding: 2px 6px;
  color: #999;
  cursor: pointer;
}

.tap-frame {
  flex: 1;
  width: 100%;
  border: 0;
  background: #f4f5f7;
}

.tap-ft {
  padding: 6px 12px;
  font-size: 12px;
  color: #9aa1ab;
  text-align: center;
  border-top: 1px solid #eee;
}
</style>
