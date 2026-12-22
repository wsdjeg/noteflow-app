# NoteFlow - Android Note Taking App

A simple and elegant Android note-taking application built with modern Android development practices.

[![Build & Release](https://github.com/wsdjeg/noteflow-app/actions/workflows/release.yml/badge.svg)](https://github.com/wsdjeg/noteflow-app/actions/workflows/release.yml)

## ✨ Features

- ✨ Create, edit, and delete notes
- 📝 Title and content support
- 📱 Material Design 3 UI
- 💾 Local persistence with Room database
- 🎨 Clean and intuitive interface
- 🕒 Auto-save timestamps
- 🔍 Note search
- ⭐ Favorite notes
- 👀 Markdown preview
- 🔄 **Built-in self update** (check GitHub Releases → download APK → install)

## 📥 Download

| Version | Status | Download |
|---------|--------|----------|
| **Stable** | ![Release](https://img.shields.io/github/v/release/wsdjeg/noteflow-app?include_prereleases) | [Latest Release](https://github.com/wsdjeg/noteflow-app/releases/latest) |
| **Dev** | ![PreRelease](https://img.shields.io/badge/status-prerelease-orange) | [PreRelease APK](https://github.com/wsdjeg/noteflow-app/releases/prerelease) |

> **Note**: PreRelease is automatically built on every push to master branch. It may contain unstable features.

## 🔄 Self Update

应用内置自更新能力，入口在 **「关于」页面 → 检查更新**。

### 工作流程

```
点击检查更新
   ↓
GET api.github.com/repos/wsdjeg/noteflow-app/releases
   ↓
比较版本号 / commit hash
   ↓
发现新版本 → 弹出更新对话框（Markdown 渲染 Release Notes）
   ↓
下载 APK 到应用专属目录（无需存储权限）
   ↓
FileProvider → 系统安装器
```

### 版本号约定

| 类型 | 格式 | 示例 |
|------|------|------|
| 开发版 | `<base>-dev-<short sha>` | `1.1-dev-abc1234` |
| 稳定版 | `<base>` | `1.1` |

CI 在构建时把短 commit hash 注入开发版版本号（`1.1-dev` → `1.1-dev-abc1234`）。

### 判断逻辑

- **开发版**：若同号正式版已发布（如本地 `1.1-dev-abc1234`，远端已有 `v1.1`），
  优先提示升级到正式版；否则比较 prerelease 的 commit hash，相同则已是最新。
- **稳定版**：从 releases 中取最新稳定版与最新预发布版，比较版本号取较大者与当前版本比较。

### 细节处理

- **ETag 缓存**：响应体与 ETag 存入 SharedPreferences，命中 `304 Not Modified` 时复用缓存
  （304 不消耗 GitHub API 未认证 60 次/小时的配额）
- **速率限制**：403 时解析 `X-RateLimit-Reset`，提示配额重置时间
- **prerelease fallback**：CI 使用 delete + recreate 更新 prerelease，
  列表接口偶尔漏掉它，此时改用 `/releases/tags/prerelease` 直接获取
- **下载可取消**：进度对话框的取消按钮触发协程取消，并清理不完整文件
- **安装权限**：Android 8.0+ 未授予「安装未知来源应用」时，跳转系统授权页
- **签名一致**：CI 缓存 debug keystore，否则自更新安装会因签名不同而失败

### 相关文件

```
app/src/main/java/com/noteflow/app/update/
├── UpdateChecker.kt   # 版本检查、版本号比较、ETag 缓存
└── Updater.kt         # APK 下载与安装

app/src/main/java/com/noteflow/app/ui/AboutActivity.kt
app/src/main/res/layout/activity_about.xml
app/src/main/res/layout/item_about_link.xml
app/src/main/res/layout/dialog_update_info.xml
app/src/main/res/layout/dialog_download_progress.xml
app/src/main/res/xml/file_paths.xml
```

## 🛠 Tech Stack

| Category | Technology |
|----------|------------|
| Language | Kotlin |
| Architecture | MVVM |
| Database | Room 2.6.1 |
| UI | Material Design 1.11.0 |
| Async | Kotlin Coroutines 1.7.3 |
| Build | Gradle 8.2 |
| Min SDK | 24 (Android 7.0) |
| Target SDK | 34 (Android 14) |

## 📁 Project Structure

```
app/src/main/java/com/noteflow/app/
├── adapter/           # RecyclerView adapters
│   └── NoteAdapter.kt
├── data/              # Database layer
│   ├── NoteDao.kt
│   └── NoteDatabase.kt
├── model/             # Data models
│   └── Note.kt
├── repository/        # Data repository
│   └── NoteRepository.kt
├── ui/                # Activities
│   ├── MainActivity.kt
│   ├── NoteDetailActivity.kt
│   └── AboutActivity.kt        # 关于 + 自更新
├── update/            # Self update
│   ├── UpdateChecker.kt
│   └── Updater.kt
└── viewmodel/         # ViewModels
    └── NoteViewModel.kt
```

## 🚀 Getting Started

### Prerequisites

- Android Studio Hedgehog | 2023.1.1+
- JDK 17
- Android SDK 34

### Build & Run

```bash
# Clone the repository
git clone https://github.com/wsdjeg/noteflow-app.git
cd noteflow-app

# Build debug APK
./gradlew assembleDebug

# Install on device
./gradlew installDebug
```

## 🔄 CI/CD Pipeline

This project uses GitHub Actions for automated builds:

| Trigger | Action |
|---------|--------|
| **Pull Request** | Build verification |
| **Push to master** | Auto PreRelease APK |
| **Tag (v\*)** | Official Release |

### Release Workflow

```
master push → 注入 commit hash → Build APK → Create/Update prerelease tag
tag v*      → Build APK → Create Release with CHANGELOG
```

PreRelease 与 Release 都会上传 APK 到 GitHub Releases，供应用内自更新下载。

## 📋 Roadmap

- [x] Note search functionality
- [x] Categories/Tags
- [x] Markdown support
- [x] Self update
- [ ] Export notes
- [ ] Cloud sync
- [ ] Dark mode
- [ ] Note reminders

## 🤝 Contributing

1. Fork the repository
2. Create feature branch (`git checkout -b feature/AmazingFeature`)
3. Commit changes (`git commit -m 'feat: add amazing feature'`)
4. Push to branch (`git push origin feature/AmazingFeature`)
5. Open a Pull Request

### Commit Convention

```
feat:     New feature
fix:      Bug fix
docs:     Documentation
style:    Code style
refactor: Refactoring
test:     Tests
chore:    Build/tools
```

## 📄 License

This project is licensed under the MIT License.

## 🙏 Acknowledgments

- [Android Jetpack](https://developer.android.com/jetpack)
- [Material Design](https://material.io/)
- [Kotlin](https://kotlinlang.org/)

