# USB 红外协议与模块说明

Rimoat 支持直接通过 Android USB Host 接口、USB 转串口驱动、音频接口（仅手动确认）以及内置硬件进行红外发射与学习。所有硬件 I/O 均在 `Dispatchers.IO` 执行：发射统一由 `core-ir/` 的 `IrTransmitterManager` 调度与加锁；学习统一由 `IrLearnerManager`、`LazyUsbLearner` 与 `SerialPortCoordinator` 调度，并通过 `UsbSessionAccess` / `UsbKeepAliveCache` 与发射侧协调独占访问及短保活回收。

## 支持的硬件与协议概览

| 设备 / 模块 | 设备标识（VID:PID） | 连接与发射协议机制 | 接收 / 学习协议 | 信号格式与限制 |
|---|---|---|---|---|
| **Tiqiaa / Tview** | `10c4:8468`、`045e:8468` | USB Bulk IN/OUT；`0x02` 外层分包（每包载荷 ≤ 56 字节，外层帧 ≤ `5 + 56 = 61` 字节）；16µs 脉冲量化与载波表索引 | Mode 2（`'R'`）进入接收，解析 `0x01` 入站分包里的 Type `'D'` 16µs 极性时序字节（默认载波 38 kHz）；结束发送 Mode 6 / Mode 0 | 33–45 kHz RAW；NEC 自动编码为 RAW；应用帧 ≤ 1024 字节、总时长 < 2 秒；以序列号匹配的 `O 09` 应答确认发送完成 |
| **ElkSmart D552** | VID `045c`，PID `0131` / `0132` / `0134` / `014a` / `0184` / `0195` / `02aa` | 连接探测发送 `FC FC FC FC`，校验 6 字节回复前缀并匹配型号 `70 01`；脉冲对字典压缩、62 字节分块 + 第 63 字节校验和（63 字节校验包） | `FC` 鉴权 + `FA` 确认 + `FE FE FE FE` 启动接收，跨包累计 6 字节帧头并解码变长进位 16µs 脉冲（默认载波 38 kHz）；结束发送 `FD FD FD FD` | RAW；NEC 自动编码为 RAW；打开前预校验 D552 字典长度 ≤ 65535，按完整写入与发送耗时等待 |
| **ElkSmart D226** | 同上（由探测型号区分） | 连接探测识别型号 `02 AA`；在脉冲对字典外层增加频率表 Huffman 压缩编码、62 字节分块 + 第 63 字节校验和 | 同上（学习仅依赖 `FC` 鉴权前缀，与发射压缩子类型无关） | RAW；NEC 自动编码为 RAW；Huffman 压缩后长度 ≤ 65535 在识别子类型后于 `ElkSmartSession.transmit()` 校验 |
| **YS-IRTM（USB-UART 模块）** | 经 `usb-serial-for-android` 探测 | 8N1、无流控；发射帧为 `[模块地址, F1, 地址字节0, 地址字节1, 命令]` | 监听 3 字节 NEC 接收帧 `[addrLo, addrHi, cmd]`（按 `addrLo xor addrHi == 0xFF` 区分标准/扩展 NEC），重建为 38 kHz RAW 并清洗 | 支持 4800 / 9600 / 19200 / 57600 bps；标准及扩展 NEC（命令反码由模块生成）；等待模块 `F1` 应答 |
| **USB IR Toy v2（CDC ACM）** | `04d8:fd08` | 115200 / 8N1；校验 `V2xx`（固件版本 ≥ 22）并进入 `S01` 采样模式；每 tick 为 `64/3` 微秒，大端 16 位计时并以 `FFFF` 结束，按 32 字节分块握手 | 复位后发送 `'S'` 进入 `S01` 采样模式，按大端 16 位 `64/3` µs tick 解码；遇 `FFFF` 或空闲间隔收尾并清理残余奇数字节，退出时复位 | 20–100 kHz RAW；NEC 自动编码为 RAW；校验缓冲区握手、`t` 字节计数及 `C`/`c` 完成应答 |
| **音频接口红外发射器（3.5mm / USB 耳机）** | 系统有线音频输出（仅手动确认） | `AudioIrTransmitter` + `AudioPcmBuilder` 生成超声波差分立体声 PCM 驱动反并联红外管 | 仅发射，不支持学习 | 要求媒体音量 ≥ 80%、申请独占瞬态音频焦点并在焦点丢失或路由变化时中止播放；自动路由不会选中音频通道 |
| **内置 OEM 学习服务（华为 / 荣耀）** | 系统服务 `android.irself.IrSelfLearningManager` | 无（发射走标准 `ConsumerIrManager`） | `HuaweiIrLearner` 通过反射调用 `deviceInit` / `startLearning` / `getLearningStatus` / `readIRFrequency` / `readIRCode` / `stopLearning`（严格先读频率再读波形） | 经 `IrSignalSanitizer` 统一清洗并钳制载波到 15–60 kHz |

## 短保活与并发调度说明

- **发射短保活（`core-ir/src/main/java/org/qinyan/rimoat/hardware/usb/UsbKeepAliveCache.kt`）**：`TiqiaaUsbTransmitter`、`ElkSmartUsbTransmitter` 与 `UsbSerialTransmitter` 共用默认 5 秒空闲超时的会话保活缓存，连续按键期间复用已打开且已鉴权的连接（IR Toy 连续发送仅首次握手），减少重开与探测耗时。
- **失效与回收**：设备拔出、权限丢失、I/O 失败、配置变更或学习会话请求独占访问时立即释放保活会话；打开前后的失效版本号校验防止并发分离/刷新后继续续租。
- **学习侧协调**：专用 USB 接收头（Tiqiaa / ElkSmart）和已配置串口接收模块由 `core-ir/src/main/java/org/qinyan/rimoat/hardware/learning/IrLearnerManager.kt` 统一管理（校验 `deviceName`、`deviceId`、VID/PID 与串口绑定参数）；`LazyUsbLearner` 在打开接收器前通知发射侧释放保活会话；串口端通过 `core-ir/src/main/java/org/qinyan/rimoat/hardware/serial/SerialPortCoordinator.kt` 实现收发互斥与设置变更通知。
- **错误收尾**：`core-ir/src/main/java/org/qinyan/rimoat/hardware/serial/SerialIrSession.kt` 中 IR Toy 发射出错或取消时仅在有界短预算（≤ 450 ms）内尽力发送结束符与复位命令，避免长时间占锁，随后由调用方立即关闭端口。

## 串口模块与底层驱动说明

- 应用通过 `usb-serial-for-android:3.9.0` 处理 CH34x、CP21xx、FTDI、PL2303 与 CDC ACM 等芯片的控制传输、波特率配置及完整写入。
- `app/src/main/res/xml/device_filter.xml` 仅挂载于 `UsbAttachActivity`（用于 `USB_DEVICE_ATTACHED` 持久授权），静态 `UsbDeviceReceiver` 仅保留权限与拔出广播。
- 接收缓冲为 4096 字节并保留未消费数据，以兼容 FTDI 状态头及单包合并多条协议应答的情况。
- 读取及写入异常、超时或协议错误均中止当前发送并释放端口锁；IR Toy 在出错后会尝试发送结束标记并复位。

### Tiqiaa / Tview 分帧细节

- 支持 30 项标准载波频率表（33–45 kHz），编码时自动匹配最接近目标频率的索引。
- 发送前自动规范化正负脉冲并拒绝零脉冲或超长帧；接收端缓冲为 64 字节，按 `0x01`/`0x02` 外层 envelope 声明的长度拼帧（每包载荷 ≤ 56 字节、完整帧 ≤ 61 字节），忽略尾部残留字节并在发送前清理历史输入缓冲。
- 学习端与发射端统一将命令序列号保持在 `1..0x7E`。

### ElkSmart D226 压缩格式

- 压缩载荷依次包含：2 字节大端符号数、按符号升序排列的 `[符号, 次数高字节, 次数低字节]` 表、1 字节补零位数与高位优先 Huffman 编码流。

## 应用内串口配置流程

1. 打开主页顶部或遥控页面的发射通道设置面板，进入“串口模块配置”。
2. 选择对应的模块类型（如 YS-IRTM 或 USB IR Toy）并填写串口参数（波特率、模块地址等）。
3. 插入 USB 设备后选择目标设备及端口序号（从 0 开始），授予 USB 权限并保存。
4. 在发射通道面板中选择自动路由或指定 USB 串口，即可使用遥控面板测试发送。

配置通过 `core-ir/src/main/java/org/qinyan/rimoat/data/SerialIrSettingsStore.kt` 原子写入应用私有目录 `filesDir/serial_ir.json`，优先按 USB 序列号匹配设备；无序列号时仅在 VID/PID 唯一匹配或当前会话明确选中时启用。冷启动硬件自检（`IrTransmitterManager.awaitInitialHardwareCheck()`）会等待 `UsbSerialTransmitter.awaitRefresh()` 读完配置并完成首次刷新。

## 公开开源参考资料

- [micropython-ys-irtm](https://github.com/mcauser/micropython-ys-irtm)：YS-IRTM 5 字节帧结构、模块地址、波特率及 `F1` 应答格式。
- [USB IR Toy 固件 (`IRs.c`)](https://github.com/DangerousPrototypes/USB_IR_Toy/blob/master/Firmware-main/IRs.c) 与 [`prj_usb_config.h`](https://github.com/DangerousPrototypes/USB_IR_Toy/blob/master/Firmware-main/prj_usb_config.h)：采样计时换算、分包握手及 `04D8:FD08` 设备标识。
- [PyIrToy](https://github.com/crleblanc/PyIrToy/blob/master/irtoy.py)：固件版本查询、32 字节分包与采样模式恢复顺序（CC BY-SA 3.0）。
- [usb-serial-for-android v3.9.0](https://github.com/mik3y/usb-serial-for-android/tree/v3.9.0)：Android USB 串口芯片驱动（MIT）。
