# 家庭助手 · 设计稿

在线设计稿（可评论、可点击试用）：https://claude.ai/artifact/1prfMAWgPduzKyphpmtMy8

## 目录

- `scenarios.md`：关键功能模块和业务场景（74 个，A1–K2）以及最终规则，用于验收和集成测试。
- `project/canvas.json`：画布索引，记录每个画板的位置、尺寸、标题，以及便签。
- `project/*.dc.html`：每个画面一个文件，内容是 HTML、内联样式，外加一小段逻辑类。
- `preview/`：本地预览器，只用于在本机查看，不影响在线设计稿。

## 本地查看

```bash
cd design/family-assistant
python3 -m http.server 8000
```

然后打开：

- http://localhost:8000/preview/ ：整张画布，可以缩放，点画板标题会在新标签页单独打开。
- http://localhost:8000/preview/frame.html?f=Main.dc.html ：单个画面。地址后面加 `&startWeek=下周` 这类参数，可以覆盖它的默认属性。

必须通过 http 服务打开。直接双击 html 文件时，浏览器会拦截读取，页面打不开。字体来自 Google Fonts，离线时会退回系统字体，排版基本不变。

## 版本管理

设计稿全部是文本文件，直接用 git 提交即可。改设计时，从在线设计稿同步最新的 `project/` 再提交，切换到任意 commit 都能本地看到那一版。

`preview/dc-lite.js` 是一个简化的运行时，支持取值 `{{ }}`、`<sc-for>`、`<sc-if>`、点击事件、状态更新和画板间跳转。它不支持 `<dc-import>` 组件嵌套和设计系统；以后设计稿用到这些时，需要再扩展它。
