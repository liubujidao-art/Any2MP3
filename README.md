# 声渡 · 万能音频转 MP3（Any2MP3）

[![GitHub release](https://img.shields.io/github/v/release/liubujidao-art/Any2MP3)](https://github.com/liubujidao-art/Any2MP3/releases)
[![License: MIT](https://img.shields.io/badge/License-MIT-blue.svg)](LICENSE)


一个完全离线、**零权限**、**完全免费**的 Android 音频转换器：把常见音频格式转成 MP3，并保留**专辑封面、歌词和常用标签**。同时支持把网易云音乐的 **NCM** 加密缓存还原成 FLAC/MP3，再转成 MP3。

- 安装包：[`dist/Any2MP3-v1.0.apk`](dist/Any2MP3-v1.0.apk) / [GitHub Releases](https://github.com/liubujidao-art/Any2MP3/releases)
- SHA-256：`6339847d0d395b26923fb5a480a12e16655762097fe48d0943d6f74069fa483d`
- 最低系统：Android 7.0（API 24）
- 目标 SDK：34
- 大小：约 0.28 MB
- 权限：**无**（AndroidManifest 中没有任何 `<uses-permission>`）
- 网络：**无**（没有 `INTERNET` 权限，也没有任何联网代码）

## 功能

- 批量转换，一次最多 40 首
- 输出 MP3 CBR：128 / 192 / 256 / 320 kbps（默认 192）
- 保留：
  - 专辑封面（ID3 `APIC`，JPEG / PNG，原始字节不转码）
  - 歌词（ID3 `USLT`；可同时导出同名 `.lrc`）
  - 标题、艺术家、专辑、专辑艺术家、作曲、流派、年份
  - 音轨号/总音轨、碟号/总碟号、BPM、comment、compilation、grouping
- 转换过程显示总进度、当前文件、识别到的格式、封面/歌词状态、成功/失败日志，可取消
- 输出到用户通过系统文件选择器指定的文件夹，不写入公共存储根目录
- 支持高采样率、24 位、5.1 多声道自动下混/重采样
- 支持 **NCM（网易云音乐）**：本地解密后识别内部 FLAC/MP3，合并 NCM 元数据与内嵌封面

## 支持的输入格式

| 格式 | 解码方式 | 封面/歌词来源 |
| --- | --- | --- |
| FLAC | 自写纯 Java FLAC 解码器（16/24 位，8–192 kHz，1–8 声道） | `PICTURE` 块、Vorbis comment（`LYRICS` 等） |
| WAV | 自写 RIFF/PCM 解码器（8/16/24/32 位 PCM、32/64 位浮点、WAVE_FORMAT_EXTENSIBLE） | `LIST/INFO`、`id3 ` 块 |
| AIFF / AIFC | 自写 AIFF 解码器（大端/`sowt` 小端 PCM、32/64 位浮点） | `NAME`/`AUTH`、`id3 ` 块 |
| MP3 | Android `MediaExtractor` + `MediaCodec` | ID3v2.2/2.3/2.4（`APIC`/`USLT`/`COMM`/文本帧），ID3v1 兜底 |
| M4A / MP4 / AAC | Android `MediaCodec` | MP4 `ilst`（`covr`、`©lyr`、`----:...:LYRICS`） |
| OGG Vorbis / Opus | Android `MediaCodec` | Vorbis comment、`METADATA_BLOCK_PICTURE`、`COVERART` |
| AMR / 3GP / WMA | Android `MediaCodec`（取决于设备是否有对应解码器） | `MediaMetadataRetriever` 兜底 |
| NCM（网易云） | 自写 NCM 容器解析 + 本地 AES/KeyBox 解密，内部按 FLAC/MP3 处理 | NCM JSON、封面帧、内部文件标签 |

> “任何格式”受设备解码器限制：APE、WavPack、TAK、DSD、Apple Music/Spotify 的 DRM 文件等不在支持范围内。加密格式目前只实现了网易云 NCM；酷狗 KGM、QQ 音乐 QMC/MFLAC 等因密钥随版本变化，本版未包含。

## 零权限是怎么做到的

应用没有申请 `READ_EXTERNAL_STORAGE`、`WRITE_EXTERNAL_STORAGE`、`MANAGE_EXTERNAL_STORAGE`、`INTERNET`、`POST_NOTIFICATIONS`、`FOREGROUND_SERVICE` 等任何权限。

1. **读取音频**：`ACTION_OPEN_DOCUMENT`（Storage Access Framework），由系统文件选择器把用户选中的文件 URI 授权给应用。
2. **写入 MP3**：`ACTION_OPEN_DOCUMENT_TREE` 让用户选择输出文件夹，再通过 `DocumentsContract.createDocument()` 创建文件。
3. 这些是 **URI 授权**，不是 Android 运行时权限；应用只能访问用户明确选择的内容。
4. NCM 解密、解码、LAME 编码全部在本机内存/缓存中完成，不使用网络。

> 因为没有前台服务权限，转换时请保持应用在前台；切到后台可能被系统回收。

## 安装与使用

1. 把 `dist/Any2MP3-v1.0.apk` 传到手机并安装（需要允许“安装未知来源应用”）。
2. 打开应用，点“选择音频文件”，可多选（MP3、FLAC、M4A、WAV、OGG、NCM 等）。
3. 点“选择保存文件夹”，选择一个可写目录（例如“下载”里的子文件夹）。
4. 选择音质；需要 `.lrc` 就保持勾选。
5. 点“开始转换”。完成后 MP3 就在所选文件夹中，文件名与源文件相同（重名时自动加序号）。

## 技术实现

| 环节 | 实现 |
| --- | --- |
| 格式识别 | 读文件头 magic，不信任扩展名；支持带前置 ID3 的 FLAC |
| FLAC 解码 | 纯 Java：位读取、帧头 CRC-8/CRC-16、常数/逐样本/固定预测/LPC 子帧、Rice/Rice2 残差、wasted bits、左右/中侧立体声 |
| WAV / AIFF 解码 | 纯 Java RIFF/AIFF 解析 + PCM/浮点转换 |
| 其他格式解码 | Android `MediaExtractor` + `MediaCodec`，支持 16/24/32 位 PCM 与 float 输出 |
| 重采样/下混 | 整数倍盒式滤波 + 非整数倍线性插值；1–8 声道下混为单/双声道 |
| MP3 编码 | [jump3r](https://codeberg.org/sciss/jump3r) 1.0.5，LAME 3.98.4 的纯 Java 移植版（LGPL-2.1） |
| 标签写入 | 自写 ID3v2.3：`TIT2` / `TPE1` / `TALB` / `TPE2` / `TCOM` / `TCON` / `TYER` / `TRCK` / `TPOS` / `TBPM` / `TCMP` / `COMM` / `USLT` / `APIC` |
| 文本编码 | ID3 UTF-16LE + BOM，兼容中文、日文、韩文、emoji |
| NCM | AES-128-ECB 解出 RC4 KeyBox，解开 NCM 元数据 JSON 与音频流；封面帧与内部标签合并 |

没有使用 Gradle/AndroidX；APK 由 `aapt2 + javac + d8 + zipalign + apksigner` 直接构建，构建脚本见 `tools/build_apk.py`。

## 已验证

在桌面 JVM 上运行了 81 项回归测试（`tools/run_jvm_test.py`），全部通过：

- FLAC 16/24 位、44.1/96 kHz、5.1 声道、封面、歌词
- WAV 16/24 位 PCM、32 位浮点、`LIST/INFO` 与 `id3 ` 块
- AIFF 大端 PCM、AIFC `sowt` 小端 PCM
- MP3 ID3v2.3：标题/艺术家/专辑/专辑艺术家/作曲/流派/年份/音轨/碟号/comment/APIC/USLT 全部读回一致
- OGG Vorbis / Opus：Vorbis comment、`METADATA_BLOCK_PICTURE` 封面、歌词
- M4A `ilst` 封面/歌词
- 中文 + emoji 标签写入后由 `mutagen` 正确读回
- NCM：用合成 NCM（AES + KeyBox + 封面帧 + 填充）验证解密音频与原始 FLAC/MP3 **逐字节一致**，并测试无元数据 NCM 的内部格式识别
- 所有生成的 MP3 都能被 `ffmpeg` 正常解码

APK 侧：

- `apksigner verify` 通过（v2/v3 签名）
- `aapt2 dump permissions` 为空，清单中无任何 `uses-permission`
- `zipalign -c 4` 通过
- DEX 中无 `javax/sound`、`java/awt`、`javax/swing`、`java/nio/file`、`java/net/Socket` 等桌面/网络引用

## 从源码构建

需要 Python 3 和网络（仅首次下载工具链）。构建 APK 不需要安装 Android Studio；可选的回归测试另外需要 ffmpeg 和 `mutagen`（`pip install mutagen`）。如果系统没有 ffmpeg，可设置环境变量 `FFMPEG` 指向可执行文件。

```powershell
# 1. 准备工具链（JDK 17、build-tools 34、platform 34、jump3r）
python tools/bootstrap.py

# 2. 生成测试音频（可选，需要 ffmpeg）
python tools/make_testdata.py

# 3. 桌面回归测试（可选，建议）
python tools/run_jvm_test.py

# 4. 编译并签名
python tools/build_apk.py
```

产物在 `dist/Any2MP3-v1.0.apk`。

构建脚本会在 `.keystore/any2mp3.jks` 生成一个本地测试签名密钥（口令 `any2mp3`，别名 `any2mp3`）。如果要发布到应用商店，请替换为你自己的密钥并妥善保管；不要使用仓库里的测试密钥发布。

## 源码结构

```
Any2MP3/
├── app/
│   ├── AndroidManifest.xml             零权限清单
│   ├── src/com/any2mp3/
│   │   ├── MainActivity.java           SAF 选择、任务调度、UI
│   │   ├── FormatDetector.java         文件头格式识别
│   │   ├── converter/                  FLAC/WAV/AIFF/MediaCodec 解码与 LAME 编码
│   │   └── metadata/                   ID3/OGG/MP4/WAV/AIFF/NCM 标签读取与 ID3v2.3 写入
│   ├── res/                            布局、颜色、图标
│   └── assets/THIRD_PARTY_NOTICES.txt
├── tools/
│   ├── bootstrap.py                    下载 JDK / Android build-tools / jump3r
│   ├── make_testdata.py                生成测试音频（ffmpeg + mutagen）
│   ├── run_jvm_test.py                 纯 Java 回归测试
│   ├── build_apk.py                    无 Gradle 构建
│   └── jvm/TestHarness.java            81 项测试入口
├── dist/Any2MP3-v1.0.apk               已签名安装包
├── testdata/                           测试时生成，不入库
├── LICENSE                             MIT
└── README.md
```

## NCM 说明与合规提醒

NCM 解密完全在手机本地完成，不上传任何数据，也不需要登录账号。

请只转换**你合法获得**的音乐文件，不要传播解密后的内容，也不要用于商业分发。NCM 解密可能与你所使用的音乐服务的用户协议存在冲突，使用前请自行确认当地法律与服务条款；本项目不对使用者的行为负责。

## 许可证

本项目原创代码以 MIT 许可证发布，见 [`LICENSE`](LICENSE)。jump3r/LAME 仍遵循其 LGPL-2.1 许可。

## 第三方许可

- jump3r / LAME：LGPL-2.1，详见 `app/assets/THIRD_PARTY_NOTICES.txt`。
- Android MediaCodec / MediaExtractor：Android 平台 API。
- FLAC/WAV/AIFF 解码、NCM 解析、各容器标签解析、ID3 写入和 Android 封装代码为本项目原创。
