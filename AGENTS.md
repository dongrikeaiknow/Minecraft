# Agent 交接卡

本仓库是给 Minecraft 主世界做的零依赖静态世界图谱，不是模组、服务端或构建工程。完整说明、数据格式、算法与接入流程见 [`README.md`](README.md)；动手前至少读完 README 的「第一次进入的新 Agent」「新世界接入清单」和「验证」。

## 先做什么

1. 看 `git status`、`git branch --show-current` 和当前 [`data/world.js`](data/world.js)，确认是否已有新世界资料。
2. 确认任务属于哪类：只接世界数据就改 [`data/world.js`](data/world.js)；改算法/校验改 [`core.js`](core.js) 和 [`tests/core.test.js`](tests/core.test.js)；改界面读 [`app.js`](app.js)、[`style.css`](style.css) 和 [`index.html`](index.html)。
3. 改完按本文件「验证」跑测试并做浏览器冒烟检查。
4. 只提交本次需要改的文件，推送到 `main`；推送后核对本地与 `origin/main` 是否同步。

## 硬约束

- 新世界资料未确认前只用示例数据；不为了填满页面编造真实世界的地点、坐标、线路、状态或底图。
- 世界数据只有 [`data/world.js`](data/world.js) 一个入口；地点 `id` 是稳定引用，换乘站复用同一 `id`。
- 不写模组、不依赖 Minecraft 运行；当前没有自动读取存档、自动识别种子或自动生成底图的适配器。
- 不引入运行依赖、构建步骤或服务端；保留根目录静态入口、[`.nojekyll`](.nojekyll) 和 GitHub Pages 的 `main` 根目录发布方式。
- `以前数据/` 是仅本机的旧存档/旧工程归档，被 [`.gitignore`](.gitignore) 忽略；不要 `git add -f`，不要让页面依赖它。新克隆没有这个目录是正常的。
- 只有用户可见的页面变化才更新 `index.html` 尾部的 `cpk-meta`（`version`、`updated`、`changelog`、摘要）；只改文档或本机归档不改页面版本号。
- 改了站牌号、换乘、寻路、布局或校验规则时，先补 [`tests/core.test.js`](tests/core.test.js) 的断言，再同步 README 的规则说明。

## 验证

```bash
node --test tests/core.test.js
```

- 当前基线是 **9/9 通过**；如果终端找不到 `node`，使用 Agent 运行时自带的 Node，不要为此给仓库增加依赖。
- 用浏览器直接打开 [`index.html`](index.html)（`file://` 即可）做冒烟检查：五个视图能切换；数据自检无异常；线路规划能算出结果；示意图筛选/缩放可用；窄屏不溢出；页面档案与顶栏反馈按钮可用。
- 提交前确认 `git status` 不含 `以前数据/` 或无意文件；推送后确认 `main` 与 `origin/main` 一致。
