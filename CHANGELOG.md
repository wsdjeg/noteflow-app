# Changelog

本文件记录 NoteFlow 的重要变更。

## [v1.1]

### 新增自更新

- **关于页面**：展示版本号、构建信息（commit hash + 构建日期），点击卡片可复制构建信息
- **检查更新**：通过 GitHub Releases API 判断是否有新版本
  - 开发版（`1.1-dev-abc1234`）→ 优先升级到同号正式版，否则比较 commit hash
  - 稳定版（`1.1`）→ 比较最新稳定版 / 预发布版版本号
  - ETag 缓存，命中 `304 Not Modified` 时复用响应体，不消耗 GitHub API 配额
  - 速率限制（403）时提示配额重置时间
- **更新对话框**：Markdown 渲染 Release Notes，展示安装包大小与发布时间
- **下载安装**：下载到应用专属目录（无需存储权限），进度对话框可取消，
  FileProvider 交给系统安装器；未授予「安装未知来源应用」时跳转对应系统设置页

### CI 增强

- 构建时把短 commit hash 注入开发版版本号（`1.1-dev` → `1.1-dev-abc1234`）
- 缓存 debug keystore，保证每次构建签名一致（否则自更新安装会因签名不一致失败）
- 使用 `gh release` + retry 替代 `softprops/action-gh-release`，规避 asset 上传 502

## [v1.0]

### 初始版本

- 笔记列表显示
- 创建 / 编辑 / 删除笔记
- 搜索笔记
- 收藏笔记
- Markdown 预览
- Room 数据库持久化

