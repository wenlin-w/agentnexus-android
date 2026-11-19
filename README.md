# AgentNexus Android App

一个很薄的原生壳：用 WebView 打开主服务的网页（界面和网页版完全一样），再加上网页做不到的几件事：

- **自己的通知通道**：前台服务连着主服务的 `/v1/notify/stream`（Server-Sent Events），收到的内容和 Web Push 一样，所以没有 Google 服务的手机也能收到授权请求、完成提醒；授权通知上可以直接「允许 / 拒绝」（需要在网页「通知」里打开这个选项）。断网、换网后自动重连，开机后自动启动。
- 语音输入要用的麦克风权限、上传文件的文件选择器、下载文件（带登录 cookie 交给系统下载管理器）。
- 外部链接用浏览器打开；返回键在网页里后退。
- 网页里的「🔔 通知」变成 App 的状态页：连接状态、通知设置、电池优化、重新连接、检查更新、更换服务器。
- 检查更新：每天一次，有新版本时提示下载安装包。

Android 8.0（API 26）以上。需要主服务 v0.5.6 以上（有 `/v1/notify/stream` 和 `/v1/releases/android`）。

## 版本

App 的版本号单独计算，写在 `VERSION`（x.y.z），versionCode = x×10000 + y×100 + z。发布用 `android-vX.Y.Z` 标签，和主服务的 `vX.Y.Z` 互不影响。

## 构建

不用 Gradle，直接调用 SDK 里的工具（`build.sh`：aapt2 → javac → d8 → zipalign → apksigner），所以在 2 GB 内存的机器上也能构建，CI 也在 na2 上跑。

```bash
# 一次性：JDK 17 和 Android SDK（约 450 MB）
sudo apt-get install -y openjdk-17-jdk-headless
# 下载 commandlinetools-linux-*.zip 解压到 /opt/android-sdk/cmdline-tools/latest，然后
/opt/android-sdk/cmdline-tools/latest/bin/sdkmanager --sdk_root=/opt/android-sdk "platforms;android-35" "build-tools;35.0.0"

make android        # → android/build/agentnexus-<version>.apk
```

## 签名

签名密钥**不在仓库里**：第一次构建时自动生成在 `~/.config/agentnexus/android-release.jks`，密码在同目录的 `android-release.pass`。**一定要备份这两个文件**：以后每个版本都必须用同一个密钥签名，换了密钥，手机会拒绝覆盖安装（只能卸载重装）。

CI 从仓库的 Actions secrets 读取同一个密钥：

| Secret | 内容 |
|---|---|
| `ANDROID_KEYSTORE_B64` | `base64 -w0 ~/.config/agentnexus/android-release.jks` |
| `ANDROID_KEYSTORE_PASS` | `cat ~/.config/agentnexus/android-release.pass` |

## 发布

```bash
echo 1.0.1 > android/VERSION && git commit -am "Android 1.0.1" && git tag android-v1.0.1 && git push origin main android-v1.0.1
```

`.gitea/workflows/android.yml` 会构建、签名，并在下载仓库 git.vipnexus.ai/bill/agentnexus 发布一个**预发行版**（附 APK 和 SHA256SUMS）。用预发行是为了不影响 `releases/download/latest/…` 这些安装链接，它们要一直指向最新的主服务版本。App 和主服务都按标签区分两类版本。
