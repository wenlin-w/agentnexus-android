# AgentNexus Android App

一个很薄的原生壳：用 WebView 打开主服务的网页（界面和网页版完全一样），再加上网页做不到的几件事：

- **自己的通知通道**：前台服务连着主服务的 `/v1/notify/stream`（Server-Sent Events），收到的内容和 Web Push 一样，所以没有 Google 服务的手机也能收到授权请求、完成提醒；授权通知上可以直接「允许 / 拒绝」（需要在网页「通知」里打开这个选项）。断网、换网后自动重连，开机后自动启动。
- 语音输入要用的麦克风权限、上传文件的文件选择器、下载文件（带登录 cookie 交给系统下载管理器）。
- 外部链接用浏览器打开；返回键在网页里后退。用 OIDC / 单点登录（飞书、Google、公司统一登录等）时，登录提供方的页面在 App 内打开，登录完成后直接回到 App（登录 cookie 保存在 App 的 WebView 里，后台连接也用它）。
- 网页里的「🔔 通知」变成 App 的状态页：连接状态、通知设置、电池优化、重新连接、检查更新、更换服务器。
- 检查更新：每天一次，有新版本时提示下载安装包。

Android 8.0（API 26）以上。需要主服务 v0.5.6 以上（有 `/v1/notify/stream` 和 `/v1/releases/android`）。

这个仓库是 [agentnexus](https://github.com/wenlin-w/agentnexus) 的子项目，挂在它的 `android/` 目录下（git submodule）：`git clone --recurse-submodules` 主仓库时会一起取下来；也可以单独 clone 这个仓库来构建。

## 应用标识

applicationId 是 `io.github.wenlin_w.agentnexus`（1.1.0 起）。1.0.x 用的是 `top.fastercdn.agentnexus`，对 Android 来说那是另一个 App，不能覆盖升级：装了 1.1.0 以后，它发现旧版还在，就会提示卸载旧版（旧版会把每条通知再发一遍，还会一直提示升级）。新版需要重新填一次服务器地址、登录。

**以后不要再改 applicationId**，否则又要所有人卸载重装。

## 版本

App 的版本号单独计算，写在 `VERSION`（x.y.z），versionCode = x×10000 + y×100 + z。发布用 `vX.Y.Z` 标签，和 `VERSION` 一致。

## 构建

不用 Gradle，直接调用 SDK 里的工具（`build.sh`：aapt2 → javac → d8 → zipalign → apksigner），所以在 2 GB 内存的机器上也能构建。

```bash
# 一次性：JDK 17 和 Android SDK（约 450 MB）
sudo apt-get install -y openjdk-17-jdk-headless
# 下载 commandlinetools-linux-*.zip 解压到 /opt/android-sdk/cmdline-tools/latest，然后
/opt/android-sdk/cmdline-tools/latest/bin/sdkmanager --sdk_root=/opt/android-sdk "platforms;android-35" "build-tools;35.0.0"

./build.sh              # → build/agentnexus-<version>.apk（在主仓库里也可以 make android）
UNSIGNED=1 ./build.sh   # → build/agentnexus-<version>-unsigned.apk（不签名，交给别处签）
```

自己构建时，签名密钥第一次构建时自动生成在 `~/.config/agentnexus/android-release.jks`，密码在同目录的 `android-release.pass`。自己签名的 App 不能覆盖安装官方发布的版本（反过来也一样），只能卸载重装。

## 发布

正式版的签名密钥只在 GitHub 上：仓库 Settings → Environments 里的 `release` 环境（建议设成需要审批，并且只允许 `v*` 标签使用），两个 secret：

| Secret | 内容 |
|---|---|
| `ANDROID_KEYSTORE_B64` | `base64 -w0 android-release.jks` |
| `ANDROID_KEYSTORE_PASS` | 密钥的密码 |

**密钥一定要离线备份**：以后每个版本都必须用同一个密钥签名，换了密钥，手机会拒绝覆盖安装（只能卸载重装）。

开发在私有仓库里进行，打标签就发布（私有仓库（gitlab.xiaoyu.ai，镜像到 Gitea，在 Gitea 的 runner 上执行）的 `.gitea/workflows/release.yml` → `scripts/github.sh` → 这里的 `.github/workflows/release.yml`）：

```bash
# 开发版（dev）：在私有仓库构建不签名的 APK，只把它推到 GitHub 的 dev 分支；GitHub 签名后发布为 pre-release
git tag v1.2.0-dev1 && git push origin v1.2.0-dev1
# 候选版（rc）：源码（完整历史）推到 GitHub 的 rc 分支，GitHub 构建、签名，发布为 pre-release
git tag v1.2.0-rc1 && git push origin v1.2.0-rc1
# 稳定版：VERSION 要和标签一致；源码（完整历史）推到 GitHub 的 main，GitHub 构建、签名，发布为 latest
echo 1.2.0 > VERSION && git commit -am "Android 1.2.0" && git tag v1.2.0 && git push origin main v1.2.0
```

三种的 versionCode 相同（由 `VERSION` 算出），所以候选版能覆盖安装开发版，稳定版能覆盖安装两者。主服务的升级通道（`--release-channel`）决定提供哪些给 App：stable 只有稳定版，rc 加上候选版，dev 全部。

私有仓库需要 secret `GH_TOKEN`：对 wenlin-w/agentnexus-android 有 contents:write 的 GitHub token。

正式版发布之后，在主仓库里把 `android` 子项目的指针移到这个标签并提交（主仓库发布正式版时会检查子项目指向的提交 GitHub 上已经有了）。
