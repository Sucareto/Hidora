<div align="center">

# Hidora

**使用已 root 的 Android 设备模拟多种 USB 设备**

</div>

---
Hidora 让已 root 的 Android 设备使用 Linux USB Gadget 功能，模拟成各种 USB 设备。  
电脑以及其他支持 USB 的设备可以直接使用，不需要安装软件或驱动。  
基于 [Android_HID_Keyboard](https://github.com/Sucareto/Android_HID_Keyboard) 全面重构，各 USB 设备功能独立实现，后续会添加更多。

## 功能介绍

主界面：选择要模拟的设备（同一时间只能启用一种），查看运行状态，进入设备界面或停用。  
每个设备有独立的设置页，USB 设备名称与 VID / PID 可在「高级设置」中修改。  
默认的 VID / PID 来自 [pid.codes](https://pid.codes/) 的测试段，仅限私下测试，正式使用请在「高级设置」中改为你有权使用的 ID。  

<p align="center">
<img src="Screenshots/main-screen.webp" width="300" alt="主界面：设备列表、运行状态与进入 / 停用按钮">
</p>

- **键盘 + 鼠标**
  - 横屏 87 键布局键盘，带 Fn 功能层
  - 修饰键按住组合、双击锁定；Caps Lock 状态与主机同步
  - 键盘类型可选全键无冲（NKRO，默认）或 Boot（用于 BIOS / UEFI、KVM 等）
  - Fn + Space 切换到鼠标界面：左 / 中 / 右键，触摸板单指移动、双指滚动
  - Fn + Enter 发送 Ctrl + Alt + Del
- **游戏手柄**
  - 协议可选 XInput（GIP，Windows 10 / 11 原生支持，含 Guide、Share 与震动）或 DirectInput
  - 可切换 Xbox / PlayStation / Nintendo 风格布局
  - 扳机可选线性或微动，摇杆可选错位或对称布局
- **IO4 控制板**
  - 兼容 837-15257 I/O CONTROL BD（俗称 IO4）
  - 支持 ゲキ！チュウマイ 三种布局，含 TEST / SERVICE / 投币与灯光
  - 要被游戏识别，需在「高级设置」中自行填写原板的 VID 与厂商名称
- **安全密钥**
  - FIDO2（CTAP 2.1）USB 安全密钥，可用于网站通行密钥、Windows 账户安全密钥、SSH（`ed25519-sk` / `ecdsa-sk`）等
  - 支持 ES256、ES384、EdDSA、ML-DSA 等算法与 hmac-secret
  - 密钥可加密备份并迁移到其他手机，也可从 Bitwarden 导入通行密钥


## 测试环境

| 设备               | 系统版本                               | 内核版本 | root 方案          |
| ------------------ | -------------------------------------- | -------- | ------------------ |
| OnePlus 13T        | ColorOS PKX110_17.0.1.201 (Android 17) | 6.6.118  | Magisk 31.1        |
| OnePlus 7 Pro      | Oxygen OS 11.0.9.1.GM21BA (Android 11) | 4.14.190 | Magisk 31.1        |
| Unihertz Jelly Max | Jelly_Max_V01.00.06 (Android 15)       | 6.1.115  | SukiSU Ultra 4.2.0 |

## 致谢

- [Android_HID_Keyboard](https://github.com/Sucareto/Android_HID_Keyboard)：感谢过去的我自己
- [USB Gadget Tool](https://github.com/tejado/android-usb-gadget)：参考了 HID gadget 设备配置
- [android-hid-client](https://github.com/Arian04/android-hid-client)：参考了设备配置方式
- [Soarer's Converter](https://geekhack.org/index.php?topic=17458.0)：Boot 键盘与 NKRO 双接口的思路来源
- [Gaming Input Protocol (GIP)](https://learn.microsoft.com/en-us/openspecs/windows_protocols/ms-gipusb/e7c90904-5e21-426e-b9ad-d82adeee0dbc)：GIP 协议参考
- [segatools](https://github.com/djhackersdev/segatools)：IO4 设备实现参考
- [Client to Authenticator Protocol](https://fidoalliance.org/specs/fido-v2.1-ps-20210615/fido-client-to-authenticator-protocol-v2.1-ps-errata-20220621.html)：安全密钥协议参考
- [libsu](https://github.com/topjohnwu/libsu)：root 服务
- [Bouncy Castle](https://www.bouncycastle.org/)：Ed25519 与 ML-DSA 签名
- [pid.codes](https://pid.codes/)：借用了 USB VID / PID
- [Claude Code](https://claude.ai)：方案探索与代码编写
- [ReoNa「Amore」](https://www.youtube.com/watch?v=6C3zYwUmMKE)：开发时听的音乐
- [Ciqong](https://github.com/Ciqong)：提供了开发环境，协助测试，精神支持
