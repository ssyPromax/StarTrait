# StarTrait — 安卓实景 AR 星空与 Tycho-2 深空照片盲解识星应用

**StarTrait** 是一款基于 **Kotlin + Jetpack Compose + CameraX** 开发的原生安卓天文观星与星野/深空照片自动盲解识星软件，现已完整整合来自 [StarTools](https://github.com/ssyPromax/StarTools) 的 **Tycho-2 星表、Stellarium 中国传统星官映射、Roman 1987 官方星座边界与抗云雾滤波算法**：

## 核心特性

1. **手机后置摄像头实景 AR 星空（主界面）**
   - 调用手机后置摄像头实时取景，融合旋转矢量传感器 $SO(3)$ 正交平滑、GPS 定位与本地恒星时（LST），在真实夜空画面上叠加 **Stellarium 全天 88 星座连线、星座中英文名称、亮星中文名与地平方位标尺**。
   - 实景双指变焦由 CameraX 控制，星图按实际倍率、镜头参数、画面旋转和预览裁切估算视场。缺少镜头参数时使用近似值。模拟星图支持拖动环视、24°~95° 缩放和回正。
   - 根据观测点的磁偏角校正真北，显示方向质量。手动城市和红光模式在重启后保留，点击观测地点可恢复自动定位。定位不可用时会标明默认观测点。
   - 寻星以太阳、月球或星座中心的投影进入准星为准，地平线下的目标暂停引导。点选星体可查看 `TYC` / `HIP` 编号与 Ballesteros 色温光谱。

2. **上传星空照片离线盲解识星（Tycho-2 深度加持）**
   - **327,962 颗 Tycho-2 + 补齐亮星空间索引（`tycho2_v10.bin`）**：采用 16 字节零拷贝 `5°×5°` 球面分块索引（覆盖至 **10.0 等**深空暗星，仅占 5.01 MB），结合 **4,208 条中国传统星官/增星 `TYC` 映射**与 **Roman (1987) B1875 岁差精确 IAU 88 星座边界表**。
   - **抗云雾与多重伪影剔除**：融合局部双包络树影缝隙剔除、局部圆环鲁棒 MAD 去云对比度门限、对径亮线抑制与二阶矩特征值偏心率滤波，自动排除**云雾干扰、树叶缝隙亮斑、模糊噪斑与飞机/卫星亮线**，并支持失焦低对比度图片二次多尺度恢复。
   - **四尺度几何四边形哈希 + 贝叶斯似然盲解**：覆盖广角手机镜头（60°~90°）至长焦深空窄视场（6°~20°），解算后通过 `Tycho2Catalog.queryCone` 毫秒级匹配全图亮星与 6~10 等 `TYC` 深空恒星。
   - **星图标注**：默认只开启星座连线，线段止于星圈边缘。「显示密度」使用指数刻度，左侧可细调亮星数量，越往右新增的星名越多，最右端显示当前筛选范围内的全部星名和 `TYC` 编号。支持 1×~6× 双指缩放和按星座筛选。
   - 在照片或「识别恒星」列表中可多选恒星。手选星圈和星名在自动标注关闭时仍然保留，保存图片时会一起导出。
   - 换图或调整视场时取消旧任务。结果页显示匹配星数、解算图尺寸和星点像素偏差中位数，偏差表示解算图上星点的拟合误差。

3. **应用更新**
   - 启动时静默查询 GitHub Releases。手动检查会复用正在进行的查询并显示结果，网络失败后可以重试。

## 编译与测试

本地开发不需要正式签名。可通过环境变量 `STARTRAIT_BENCHMARK_PHOTO` 指定参考实拍星图，缺少样本时对应测试会跳过。

```powershell
.\gradlew.bat testDebugUnitTest assembleDebug
```

正式构建使用 `.\gradlew.bat assembleRelease`。通过 `STARTRAIT_KEYSTORE` 或本机 `local.properties` 的 `startrait.keystore` 指向原版密钥库，密码可由 `STARTRAIT_STORE_PASSWORD` 与 `STARTRAIT_KEY_PASSWORD` 提供。构建会校验证书指纹，防止签名不匹配导致旧版无法覆盖升级。请将密钥库和凭据保存在仓库外。

## Contributors / 贡献者

<table>
  <tr>
    <td align=center>
      <a href=https://github.com/ssyPromax>
        <img src=https://avatars.githubusercontent.com/u/177380592?v=4&s=80 width=64 height=64 alt=ssyPromax /><br />
        <sub><b>ssyPromax</b></sub>
      </a>
    </td>
    <td align=center>
      <a href=https://github.com/google-antigravity>
        <img src=https://avatars.githubusercontent.com/u/358880572?v=4&s=80 width=64 height=64 alt=Antigravity /><br />
        <sub><b>Antigravity</b></sub>
      </a>
    </td>
    <td align=center>
      <a href=https://github.com/codex>
        <img src=https://avatars.githubusercontent.com/u/267193182?v=4&s=80 width=64 height=64 alt=Codex /><br />
        <sub><b>Codex</b></sub>
      </a>
    </td>
  </tr>
</table>
